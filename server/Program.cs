using System.Collections.Concurrent;
using System.Globalization;
using System.Net;
using System.Net.Sockets;
using System.Security.Claims;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Threading.RateLimiting;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Antiforgery;
using Microsoft.AspNetCore.DataProtection;
using Microsoft.AspNetCore.Identity;
using Microsoft.Data.Sqlite;
using QRCoder;

var builder = WebApplication.CreateBuilder(args);
var keyDirectory = new DirectoryInfo(Path.Combine(builder.Environment.ContentRootPath, "data", "keys"));
keyDirectory.Create();

builder.Services.AddDataProtection().PersistKeysToFileSystem(keyDirectory);
builder.Services.AddAuthentication("session").AddCookie("session", options => {
    options.Cookie.Name = "motioncam.session";
    options.Cookie.HttpOnly = true;
    options.Cookie.SameSite = SameSiteMode.Lax;
    options.Cookie.SecurePolicy = CookieSecurePolicy.SameAsRequest;
    options.ExpireTimeSpan = TimeSpan.FromHours(24);
    options.SlidingExpiration = true;
    options.Events.OnRedirectToLogin = c => { c.Response.StatusCode = 401; return Task.CompletedTask; };
    options.Events.OnRedirectToAccessDenied = c => { c.Response.StatusCode = 403; return Task.CompletedTask; };
});
builder.Services.AddAuthorization();
builder.Services.AddAntiforgery(o => {
    o.HeaderName = "X-CSRF-TOKEN";
    o.Cookie.SameSite = SameSiteMode.Lax;
    o.Cookie.SecurePolicy = CookieSecurePolicy.SameAsRequest;
});
builder.Services.AddRateLimiter(options => {
    options.RejectionStatusCode = 429;
    options.AddPolicy("login", c => RateLimitPartition.GetFixedWindowLimiter(
        c.Connection.RemoteIpAddress?.ToString() ?? "unknown",
        _ => new FixedWindowRateLimiterOptions { PermitLimit = 15, Window = TimeSpan.FromMinutes(1), QueueLimit = 0 }));
});
builder.WebHost.ConfigureKestrel(o => o.Limits.MaxRequestBodySize = 2 * 1024 * 1024);

var app = builder.Build();
var dbFile = Path.Combine(app.Environment.ContentRootPath, "data", "motioncam.db");
Directory.CreateDirectory(Path.GetDirectoryName(dbFile)!);
SQLitePCL.Batteries_V2.Init();

var connectionString = new SqliteConnectionStringBuilder {
    DataSource = dbFile,
    Mode = SqliteOpenMode.ReadWriteCreate,
    DefaultTimeout = 10
}.ToString();

SqliteConnection OpenDb() {
    var c = new SqliteConnection(connectionString);
    c.Open();
    using var q = c.CreateCommand();
    q.CommandText = "PRAGMA foreign_keys=ON; PRAGMA busy_timeout=5000;";
    q.ExecuteNonQuery();
    return c;
}

var passwordHasher = new PasswordHasher<string>();

using (var db = OpenDb()) {
    using var q = db.CreateCommand();
    q.CommandText = """
    PRAGMA journal_mode=WAL;
    CREATE TABLE IF NOT EXISTS archive_config (id INTEGER PRIMARY KEY, mib INTEGER NOT NULL);
    INSERT OR IGNORE INTO archive_config VALUES(1,1024);
    CREATE TABLE IF NOT EXISTS users (
        id INTEGER PRIMARY KEY,
        username TEXT NOT NULL UNIQUE COLLATE NOCASE,
        password TEXT NOT NULL,
        admin INTEGER NOT NULL DEFAULT 0,
        disabled INTEGER NOT NULL DEFAULT 0
    );
    CREATE TABLE IF NOT EXISTS cameras (
        id TEXT PRIMARY KEY,
        owner INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        name TEXT NOT NULL,
        token_hash TEXT NOT NULL UNIQUE,
        last_seen INTEGER NOT NULL DEFAULT 0,
        allow_remote INTEGER NOT NULL DEFAULT 0,
        threshold INTEGER NOT NULL DEFAULT 80,
        tail_seconds INTEGER NOT NULL DEFAULT 10,
        desired_threshold INTEGER,
        desired_tail INTEGER,
        revision INTEGER NOT NULL DEFAULT 0,
        consent_epoch INTEGER NOT NULL DEFAULT 0
    );
    CREATE TABLE IF NOT EXISTS clips(camera TEXT REFERENCES cameras(id) ON DELETE CASCADE, name TEXT, created INTEGER, bytes INTEGER, video BLOB, PRIMARY KEY(camera,name));
    """;
    q.ExecuteNonQuery();

    using (var column = db.CreateCommand()) {
        column.CommandText = "SELECT COUNT(*) FROM pragma_table_info('cameras') WHERE name='consent_epoch'";
        if (Convert.ToInt64(column.ExecuteScalar()) == 0) {
            using var migration = db.CreateCommand();
            migration.CommandText = "ALTER TABLE cameras ADD COLUMN consent_epoch INTEGER NOT NULL DEFAULT 0";
            migration.ExecuteNonQuery();
        }
    }

    using var count = db.CreateCommand();
    count.CommandText = "SELECT COUNT(*) FROM users WHERE admin=1";
    if (Convert.ToInt64(count.ExecuteScalar(), CultureInfo.InvariantCulture) == 0) {
        var configuredName = Environment.GetEnvironmentVariable("MOTIONCAM_ADMIN_USER")?.Trim();
        var adminName = string.IsNullOrWhiteSpace(configuredName) ? "admin" : configuredName;
        using var exists = db.CreateCommand();
        exists.CommandText = "SELECT COUNT(*) FROM users WHERE username=$n";
        var nameParameter = exists.Parameters.AddWithValue("$n", adminName);
        for (var suffix = 0; Convert.ToInt64(exists.ExecuteScalar()) != 0; suffix++) {
            if (!string.IsNullOrWhiteSpace(configuredName)) throw new InvalidOperationException("The configured administrator username already belongs to an existing account. Choose a different MOTIONCAM_ADMIN_USER.");
            adminName = suffix == 0 ? "superadmin" : "superadmin" + suffix;
            nameParameter.Value = adminName;
        }
        var adminPassword = Environment.GetEnvironmentVariable("MOTIONCAM_ADMIN_PASSWORD");
        var generatedPassword = string.IsNullOrWhiteSpace(adminPassword);
        if (generatedPassword) adminPassword = Convert.ToBase64String(RandomNumberGenerator.GetBytes(18));
        if (adminName.Length is < 3 or > 64 || !adminName.All(ch => char.IsAsciiLetterOrDigit(ch) || ch is '_' or '-' or '.') || adminPassword!.Length is < 12 or > 256)
            throw new InvalidOperationException("Use a valid administrator name and a password of 12 to 256 characters.");
        if (generatedPassword) File.WriteAllText(Path.Combine(app.Environment.ContentRootPath, "data", "bootstrap-admin.txt"), $"Username: {adminName}\nPassword: {adminPassword}\nChange this initial password from the server dashboard.\n");
        using var insert = db.CreateCommand();
        insert.CommandText = "INSERT INTO users(username,password,admin,disabled) VALUES($n,$p,1,0)";
        insert.Parameters.AddWithValue("$n", adminName);
        insert.Parameters.AddWithValue("$p", passwordHasher.HashPassword(adminName, adminPassword));
        insert.ExecuteNonQuery();
        Console.WriteLine("==============================================================");
        Console.WriteLine($"[MotionCam] Super Admin Created -> Username: {adminName}");
        Console.WriteLine("==============================================================");
    }
}

var frames = new ConcurrentDictionary<string, FrameState>();
_ = Task.Run(async () => {
    while (!app.Lifetime.ApplicationStopping.IsCancellationRequested) {
        try { await Task.Delay(TimeSpan.FromSeconds(30), app.Lifetime.ApplicationStopping); }
        catch (OperationCanceledException) { break; }
        var now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        foreach (var entry in frames) {
            lock (entry.Value) {
                if (now - entry.Value.LastViewer > 30 && now - entry.Value.LastFrame > 30)
                    frames.TryRemove(entry.Key, out _);
            }
        }
    }
});

long Now() => DateTimeOffset.UtcNow.ToUnixTimeSeconds();
long UserId(HttpContext c) => long.TryParse(c.User.FindFirstValue(ClaimTypes.NameIdentifier), out var id) ? id : 0;
string HashToken(string token) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(token)));

string? DeviceId(HttpContext c) {
    var auth = c.Request.Headers.Authorization.ToString();
    if (!auth.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase) || auth.Length > 256) return null;
    var rawToken = auth[7..].Trim().ToUpperInvariant();
    using var db = OpenDb();
    using var q = db.CreateCommand();
    q.CommandText = "SELECT c.id FROM cameras c JOIN users u ON u.id=c.owner WHERE c.token_hash=$t AND u.disabled=0";
    q.Parameters.AddWithValue("$t", HashToken(rawToken));
    return q.ExecuteScalar() as string;
}

bool Owns(long user, string camera) {
    using var db = OpenDb();
    using var q = db.CreateCommand();
    q.CommandText = "SELECT COUNT(*) FROM cameras WHERE id=$i AND owner=$u";
    q.Parameters.AddWithValue("$i", camera);
    q.Parameters.AddWithValue("$u", user);
    return Convert.ToInt64(q.ExecuteScalar()) == 1;
}

string SuggestBaseUrl(HttpContext c) {
    var host = c.Request.Host.Host;
    var port = c.Request.Host.Port ?? (c.Request.IsHttps ? 443 : 80);
    if (host is "localhost" or "127.0.0.1" or "0.0.0.0" or "::1") {
        try {
            foreach (var ip in Dns.GetHostEntry(Dns.GetHostName()).AddressList) {
                if (ip.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(ip)) {
                    host = ip.ToString();
                    break;
                }
            }
        } catch { }
    }
    var defaultPort = (c.Request.IsHttps && port == 443) || (!c.Request.IsHttps && port == 80);
    return $"{c.Request.Scheme}://{host}{(defaultPort ? "" : ":" + port)}";
}

string GenerateQrSvg(string url, string name, string token) {
    var payload = JsonSerializer.Serialize(new { url, name, token });
    using var generator = new QRCodeGenerator();
    using var data = generator.CreateQrCode(payload, QRCodeGenerator.ECCLevel.M);
    var svg = new SvgQRCode(data);
    return svg.GetGraphic(8, "#09121f", "#ffffff", true);
}

bool ValidPairUrl(string? url) => url is { Length: <= 512 } && Uri.TryCreate(url, UriKind.Absolute, out var parsed)
    && (parsed.Scheme == "https" || (parsed.Scheme == "http" && app.Configuration.GetValue<bool>("AllowRemoteHttp"))) && !string.IsNullOrEmpty(parsed.Host) && parsed.UserInfo.Length == 0
    && parsed.AbsolutePath == "/" && parsed.Query.Length == 0 && parsed.Fragment.Length == 0;

app.Use(async (c, next) => {
    if (!app.Configuration.GetValue<bool>("AllowRemoteHttp") && !c.Request.IsHttps && !IPAddress.IsLoopback(c.Connection.RemoteIpAddress ?? IPAddress.None)) {
        c.Response.StatusCode = 400;
        await c.Response.WriteAsync("HTTPS is required for remote connections");
        return;
    }
    c.Response.Headers["X-Content-Type-Options"] = "nosniff";
    c.Response.Headers["X-Frame-Options"] = "DENY";
    if (c.Request.Path.StartsWithSegments("/api")) c.Response.Headers.CacheControl = "no-store";
    c.Response.Headers["Content-Security-Policy"] = "default-src 'self'; img-src 'self' blob: data:; style-src 'self' 'unsafe-inline'; script-src 'self'; frame-ancestors 'none'; base-uri 'none'";
    await next();
});

app.UseDefaultFiles();
app.UseStaticFiles();
app.UseRouting();
app.UseRateLimiter();
app.UseAuthentication();

app.Use(async (c, next) => {
    if (c.User.Identity?.IsAuthenticated == true) {
        using var db = OpenDb();
        using var q = db.CreateCommand();
        q.CommandText = "SELECT disabled FROM users WHERE id=$id";
        q.Parameters.AddWithValue("$id", UserId(c));
        var disabled = q.ExecuteScalar();
        if (disabled == null || Convert.ToInt32(disabled) != 0) {
            await c.SignOutAsync("session");
            c.Response.StatusCode = 401;
            return;
        }
    }
    if (c.Request.Path.StartsWithSegments("/api") && !c.Request.Path.StartsWithSegments("/api/device") && !HttpMethods.IsGet(c.Request.Method)) {
        try { await c.RequestServices.GetRequiredService<IAntiforgery>().ValidateRequestAsync(c); }
        catch (AntiforgeryValidationException) {
            c.Response.StatusCode = 400;
            await c.Response.WriteAsJsonAsync(new { error = "نشست امنیتی منقضی شده؛ صفحه را رفرش کنید." });
            return;
        }
    }
    await next();
});

app.UseAuthorization();

app.MapGet("/api/csrf", (HttpContext c, IAntiforgery anti) => Results.Ok(new {
    token = anti.GetAndStoreTokens(c).RequestToken,
    suggestedUrl = SuggestBaseUrl(c)
}));

app.MapGet("/api/me", (HttpContext c) => c.User.Identity?.IsAuthenticated == true
    ? Results.Ok(new {
        id = UserId(c),
        username = c.User.Identity.Name,
        admin = c.User.IsInRole("admin"),
        suggestedUrl = SuggestBaseUrl(c)
    })
    : Results.Unauthorized());

app.MapPost("/api/login", async (HttpContext c, AccountInput input) => {
    var username = input.Username?.Trim() ?? "";
    var password = input.Password ?? "";
    if (username.Length is < 3 or > 64 || password.Length is < 6 or > 256)
        return Results.BadRequest(new { error = "نام کاربری یا رمز عبور معتبر نیست." });

    using var db = OpenDb();
    using var q = db.CreateCommand();
    q.CommandText = "SELECT id,username,password,admin,disabled FROM users WHERE username=$n";
    q.Parameters.AddWithValue("$n", username);
    using var r = q.ExecuteReader();
    if (!r.Read())
        return Results.Json(new { error = "نام کاربری یا رمز عبور اشتباه است." }, statusCode: 401);
    if (r.GetInt32(4) != 0)
        return Results.Json(new { error = "این حساب کاربری توسط سوپر ادمین غیرفعال شده است." }, statusCode: 403);

    var canonicalUser = r.GetString(1);
    var verify = passwordHasher.VerifyHashedPassword(canonicalUser, r.GetString(2), password);
    if (verify == PasswordVerificationResult.Failed)
        verify = passwordHasher.VerifyHashedPassword(username, r.GetString(2), password);
    if (verify == PasswordVerificationResult.Failed)
        return Results.Json(new { error = "نام کاربری یا رمز عبور اشتباه است." }, statusCode: 401);

    var claims = new List<Claim> {
        new(ClaimTypes.NameIdentifier, r.GetInt64(0).ToString()),
        new(ClaimTypes.Name, canonicalUser)
    };
    if (r.GetInt32(3) != 0) claims.Add(new(ClaimTypes.Role, "admin"));

    await c.SignInAsync("session", new ClaimsPrincipal(new ClaimsIdentity(claims, "session")));
    return Results.Ok(new { ok = true, username = canonicalUser, admin = r.GetInt32(3) != 0 });
}).RequireRateLimiting("login");

app.MapPost("/api/logout", async (HttpContext c) => {
    await c.SignOutAsync("session");
    return Results.Ok(new { ok = true });
}).RequireAuthorization();

app.MapPost("/api/me/password", (HttpContext c, ChangePasswordInput input) => {
    var currentPass = input.CurrentPassword ?? "";
    var newPass = input.NewPassword ?? "";
    if (newPass.Length is < 6 or > 256)
        return Results.BadRequest(new { error = "رمز عبور جدید باید حداقل ۶ کاراکتر باشد." });

    using var db = OpenDb();
    using var q = db.CreateCommand();
    q.CommandText = "SELECT username,password FROM users WHERE id=$id";
    q.Parameters.AddWithValue("$id", UserId(c));
    using var r = q.ExecuteReader();
    if (!r.Read()) return Results.Unauthorized();
    var username = r.GetString(0);
    var hash = r.GetString(1);
    r.Close();

    if (passwordHasher.VerifyHashedPassword(username, hash, currentPass) == PasswordVerificationResult.Failed)
        return Results.BadRequest(new { error = "رمز عبور فعلی اشتباه است." });

    using var u = db.CreateCommand();
    u.CommandText = "UPDATE users SET password=$p WHERE id=$id";
    u.Parameters.AddWithValue("$p", passwordHasher.HashPassword(username, newPass));
    u.Parameters.AddWithValue("$id", UserId(c));
    u.ExecuteNonQuery();
    if (c.User.IsInRole("admin")) {
        var initialFile = Path.Combine(app.Environment.ContentRootPath, "data", "bootstrap-admin.txt");
        if (File.Exists(initialFile)) File.Delete(initialFile);
    }
    return Results.Ok(new { ok = true });
}).RequireAuthorization();

app.MapGet("/api/cameras", (HttpContext c) => {
    using var db = OpenDb();
    using var q = db.CreateCommand();
    q.CommandText = "SELECT id,name,last_seen,allow_remote,threshold,tail_seconds FROM cameras WHERE owner=$u ORDER BY name";
    q.Parameters.AddWithValue("$u", UserId(c));
    using var r = q.ExecuteReader();
    var list = new List<object>();
    var now = Now();
    while (r.Read()) {
        var lastSeen = r.GetInt64(2);
        string? motion = null;
        if (frames.TryGetValue(r.GetString(0), out var cameraState)) {
            lock (cameraState) if (now - cameraState.MotionTime < 12) motion = cameraState.Motion;
        }
        list.Add(new {
            motion,
            id = r.GetString(0),
            name = r.GetString(1),
            online = now - lastSeen < 15,
            lastSeen,
            allowRemote = r.GetInt32(3) != 0,
            threshold = r.GetInt32(4),
            tailSeconds = r.GetInt32(5)
        });
    }
    return Results.Ok(list);
}).RequireAuthorization();

app.MapPost("/api/cameras", (HttpContext c, CameraInput input) => {
    var baseUrl = string.IsNullOrWhiteSpace(input.ServerUrl) ? SuggestBaseUrl(c) : input.ServerUrl.Trim().TrimEnd('/');
    if (!ValidPairUrl(baseUrl)) return Results.BadRequest(new { error = "آدرس HTTPS قابل دسترس برای گوشی وارد کنید." });
    var name = input.Name?.Trim() ?? "";
    if (name.Length is < 1 or > 80)
        return Results.BadRequest(new { error = "نام دوربین باید بین ۱ تا ۸۰ نویسه باشد." });
    var id = Guid.NewGuid().ToString("N");
    var token = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
    using var db = OpenDb();
    using var q = db.CreateCommand();
    q.CommandText = "INSERT INTO cameras(id,owner,name,token_hash) VALUES($i,$u,$n,$t)";
    q.Parameters.AddWithValue("$i", id);
    q.Parameters.AddWithValue("$u", UserId(c));
    q.Parameters.AddWithValue("$n", name);
    q.Parameters.AddWithValue("$t", HashToken(token));
    q.ExecuteNonQuery();

    var qrSvg = GenerateQrSvg(baseUrl, name, token);
    return Results.Ok(new { id, name, token, serverUrl = baseUrl, qrSvg });
}).RequireAuthorization();

app.MapPost("/api/cameras/qr", (HttpContext c, QrBuildInput input) => {
    var url = (input.ServerUrl ?? "").Trim().TrimEnd('/');
    var name = (input.Name ?? "").Trim();
    var token = (input.Token ?? "").Trim().ToUpperInvariant();
    if (!ValidPairUrl(url) || name.Length is < 1 or > 80 || token.Length != 64 || !token.All(char.IsAsciiHexDigit))
        return Results.BadRequest(new { error = "اطلاعات ساخت QR ناقص است." });
    using var db = OpenDb(); using var q = db.CreateCommand();
    q.CommandText = "SELECT name FROM cameras WHERE token_hash=$t AND owner=$u";
    q.Parameters.AddWithValue("$t", HashToken(token)); q.Parameters.AddWithValue("$u", UserId(c));
    var storedName = q.ExecuteScalar() as string;
    return storedName is null ? Results.NotFound() : Results.Ok(new { qrSvg = GenerateQrSvg(url, storedName, token) });
}).RequireAuthorization();

app.MapPost("/api/cameras/{id}/rename", (HttpContext c, string id, CameraInput input) => {
    var name = input.Name?.Trim() ?? "";
    if (name.Length is < 1 or > 80) return Results.BadRequest(new { error = "نام دوربین معتبر نیست." });
    using var db = OpenDb();
    using var q = db.CreateCommand();
    q.CommandText = "UPDATE cameras SET name=$n WHERE id=$i AND owner=$u";
    q.Parameters.AddWithValue("$n", name);
    q.Parameters.AddWithValue("$i", id);
    q.Parameters.AddWithValue("$u", UserId(c));
    return q.ExecuteNonQuery() == 1 ? Results.Ok(new { ok = true }) : Results.NotFound();
}).RequireAuthorization();

app.MapPost("/api/cameras/{id}/rotate", (HttpContext c, string id, RotateInput? input) => {
    if (!Owns(UserId(c), id)) return Results.NotFound();
    var baseUrl = string.IsNullOrWhiteSpace(input?.ServerUrl) ? SuggestBaseUrl(c) : input.ServerUrl.Trim().TrimEnd('/');
    if (!ValidPairUrl(baseUrl)) return Results.BadRequest(new { error = "آدرس HTTPS قابل دسترس برای گوشی وارد کنید." });
    var token = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
    using var db = OpenDb();
    using var getName = db.CreateCommand();
    getName.CommandText = "SELECT name FROM cameras WHERE id=$i AND owner=$u";
    getName.Parameters.AddWithValue("$i", id);
    getName.Parameters.AddWithValue("$u", UserId(c));
    var camName = getName.ExecuteScalar() as string;
    if (camName is null) return Results.NotFound();

    using var q = db.CreateCommand();
    q.CommandText = "UPDATE cameras SET token_hash=$t,last_seen=0,allow_remote=0,desired_threshold=NULL,desired_tail=NULL,revision=revision+1 WHERE id=$i AND owner=$u";
    q.Parameters.AddWithValue("$t", HashToken(token));
    q.Parameters.AddWithValue("$i", id);
    q.Parameters.AddWithValue("$u", UserId(c));
    q.ExecuteNonQuery();
    frames.TryRemove(id, out _);

    var qrSvg = GenerateQrSvg(baseUrl, camName, token);
    return Results.Ok(new { id, name = camName, token, serverUrl = baseUrl, qrSvg });
}).RequireAuthorization();

app.MapPost("/api/cameras/{id}/delete", (HttpContext c, string id) => {
    using var db = OpenDb();
    using var q = db.CreateCommand();
    q.CommandText = "DELETE FROM cameras WHERE id=$i AND owner=$u";
    q.Parameters.AddWithValue("$i", id);
    q.Parameters.AddWithValue("$u", UserId(c));
    if (q.ExecuteNonQuery() != 1) return Results.NotFound();
    frames.TryRemove(id, out _);
    return Results.Ok(new { ok = true });
}).RequireAuthorization();

app.MapPost("/api/cameras/{id}/settings", (HttpContext c, string id, SettingsInput input) => {
    if (!Owns(UserId(c), id)) return Results.NotFound();
    if (input.Threshold is < 1 or > 200 || input.TailSeconds is < 1 or > 86400)
        return Results.BadRequest(new { error = "مقدار تنظیمات معتبر نیست." });
    using var db = OpenDb();
    using var q = db.CreateCommand();
    q.CommandText = "UPDATE cameras SET desired_threshold=$t,desired_tail=$s,revision=revision+1 WHERE id=$i AND owner=$u AND allow_remote=1 AND last_seen>=$cut";
    q.Parameters.AddWithValue("$t", input.Threshold);
    q.Parameters.AddWithValue("$s", input.TailSeconds);
    q.Parameters.AddWithValue("$i", id);
    q.Parameters.AddWithValue("$u", UserId(c));
    q.Parameters.AddWithValue("$cut", Now() - 15);
    return q.ExecuteNonQuery() == 1
        ? Results.Ok(new { ok = true })
        : Results.Conflict(new { error = "دوربین آفلاین است یا اجازهٔ تغییر تنظیمات از سرور در گوشی فعال نیست." });
}).RequireAuthorization();

app.MapGet("/api/cameras/{id}/frame", (HttpContext c, string id) => {
    if (!Owns(UserId(c), id)) return Results.NotFound();
    var frame = frames.GetOrAdd(id, _ => new FrameState());
    lock (frame) {
        frame.LastViewer = Now();
        c.Response.Headers.CacheControl = "no-store";
        return frame.Image is not null && Now() - frame.LastFrame < 10
            ? Results.File(frame.Image, "image/jpeg")
            : Results.NoContent();
    }
}).RequireAuthorization();

app.MapGet("/api/device/poll", (HttpContext c) => {
    var id = DeviceId(c);
    if (id is null) return Results.Unauthorized();
    bool allow = c.Request.Query["allow"] == "1";
    int.TryParse(c.Request.Query["threshold"], out var threshold);
    int.TryParse(c.Request.Query["tail"], out var tail);
    int.TryParse(c.Request.Query["ack"], out var ack);
    long.TryParse(c.Request.Query["epoch"], out var epoch);

    using var db = OpenDb();
    using var q = db.CreateCommand();
    q.CommandText = """
        UPDATE cameras SET
            last_seen=$now,
            allow_remote=$a,
            threshold=$t,
            tail_seconds=$s,
            desired_threshold=CASE WHEN $a=0 OR consent_epoch<>$e THEN NULL ELSE desired_threshold END,
            desired_tail=CASE WHEN $a=0 OR consent_epoch<>$e THEN NULL ELSE desired_tail END,
            consent_epoch=$e
        WHERE id=$i
    """;
    q.Parameters.AddWithValue("$now", Now());
    q.Parameters.AddWithValue("$a", allow ? 1 : 0);
    q.Parameters.AddWithValue("$t", Math.Clamp(threshold, 1, 200));
    q.Parameters.AddWithValue("$s", Math.Clamp(tail, 1, 86400));
    q.Parameters.AddWithValue("$e", epoch);
    q.Parameters.AddWithValue("$i", id);
    q.ExecuteNonQuery();

    using var get = db.CreateCommand();
    get.CommandText = "SELECT revision,desired_threshold,desired_tail,name FROM cameras WHERE id=$i";
    get.Parameters.AddWithValue("$i", id);
    using var r = get.ExecuteReader();
    r.Read();
    int rev = r.GetInt32(0);
    int? wantedThreshold = allow && rev > ack && !r.IsDBNull(1) ? r.GetInt32(1) : null;
    int? wantedTail = allow && rev > ack && !r.IsDBNull(2) ? r.GetInt32(2) : null;

    var frame = frames.GetOrAdd(id, _ => new FrameState());
    bool watching;
    lock (frame) {
        watching = Now() - frame.LastViewer < 6;
        if (Guid.TryParseExact(c.Request.Query["motion"], "D", out var eventId) && eventId.ToString() != frame.Motion) {
            frame.Motion = eventId.ToString(); frame.MotionTime = Now();
        }
    }
    return Results.Ok(new { name = r.GetString(3), watching, revision = rev, threshold = wantedThreshold, tailSeconds = wantedTail });
});

app.MapPost("/api/device/frame", async (HttpContext c) => {
    var id = DeviceId(c);
    if (id is null) return Results.Unauthorized();
    var state = frames.GetOrAdd(id, _ => new FrameState());
    lock (state) if (Now() - state.LastViewer >= 6) return Results.NoContent();
    if (c.Request.ContentLength is null or <= 0 or > 1500000 || c.Request.ContentType != "image/jpeg")
        return Results.BadRequest();
    using var buffer = new MemoryStream();
    await c.Request.Body.CopyToAsync(buffer);
    var image = buffer.ToArray();
    if (image.Length < 4 || image[0] != 0xff || image[1] != 0xd8 || image[^2] != 0xff || image[^1] != 0xd9)
        return Results.BadRequest();
    lock (state) {
        if (Now() - state.LastViewer < 6) {
            state.Image = image;
            state.LastFrame = Now();
        }
    }
    return Results.NoContent();
});

app.MapGet("/api/admin/quota", (HttpContext c) => {
    if (!c.User.IsInRole("admin")) return Results.Forbid();
    using var db = OpenDb(); using var cmd = db.CreateCommand();
    cmd.CommandText = "SELECT mib FROM archive_config WHERE id=1";
    return Results.Ok(Convert.ToInt64(cmd.ExecuteScalar()));
}).RequireAuthorization();
app.MapPost("/api/admin/quota", (HttpContext c, Quota input) => {
    if (!c.User.IsInRole("admin")) return Results.Forbid();
    if (input.Mib is < 1 or > 1048576) return Results.BadRequest();
    using var db = OpenDb(); using var cmd = db.CreateCommand();
    cmd.CommandText = "UPDATE archive_config SET mib=$m WHERE id=1";
    cmd.Parameters.AddWithValue("$m",input.Mib); cmd.ExecuteNonQuery(); return Results.NoContent();
}).RequireAuthorization();
app.MapPost("/api/device/clips/{name}", async (HttpContext c, string name) => {
    var camera = DeviceId(c); if (camera == null) return Results.Unauthorized();
    if (!System.Text.RegularExpressions.Regex.IsMatch(name, @"^motion_[0-9]+_[a-zA-Z0-9-]+\.mp4$") || name.Length > 96 ||
        c.Request.ContentLength is not long length || length < 12 || length > 32*1048576 || c.Request.ContentType != "video/mp4") return Results.BadRequest();
    var feature = c.Features.Get<Microsoft.AspNetCore.Http.Features.IHttpMaxRequestBodySizeFeature>();
    if (feature != null && !feature.IsReadOnly) feature.MaxRequestBodySize = 32*1048576;
    byte[] video = new byte[(int)length]; await c.Request.Body.ReadExactlyAsync(video);
    if (!video.AsSpan(4,4).SequenceEqual("ftyp"u8)) return Results.BadRequest();
    using var db = OpenDb(); using var tx = db.BeginTransaction(); using var cmd = db.CreateCommand(); cmd.Transaction=tx;
    cmd.Parameters.AddWithValue("$c",camera); cmd.Parameters.AddWithValue("$n",name);
    cmd.CommandText="SELECT COUNT(*) FROM clips WHERE camera=$c AND name=$n";
    if(Convert.ToInt64(cmd.ExecuteScalar())!=0) return Results.NoContent();
    cmd.CommandText="SELECT mib*1048576 - (SELECT COALESCE(SUM(bytes),0) FROM clips) FROM archive_config WHERE id=1";
    if(Convert.ToInt64(cmd.ExecuteScalar())<length) return Results.StatusCode(507);
    cmd.CommandText="INSERT INTO clips VALUES($c,$n,$t,$s,$v)";
    cmd.Parameters.AddWithValue("$t",Now()); cmd.Parameters.AddWithValue("$s",length); cmd.Parameters.AddWithValue("$v",video);
    cmd.ExecuteNonQuery(); tx.Commit(); return Results.NoContent();
});
app.MapGet("/api/cameras/{id}/clips", (HttpContext c,string id) => {
    if (!Owns(UserId(c),id)) return Results.NotFound();
    using var db=OpenDb(); using var cmd=db.CreateCommand();
    cmd.CommandText="SELECT name FROM clips WHERE camera=$c ORDER BY created DESC,name DESC"; cmd.Parameters.AddWithValue("$c",id);
    using var reader=cmd.ExecuteReader(); var names=new List<string>(); while(reader.Read()) names.Add(reader.GetString(0));
    return Results.Ok(names);
}).RequireAuthorization();
app.MapGet("/api/cameras/{id}/clips/{name}", (HttpContext c,string id,string name) => {
    if (!Owns(UserId(c),id)) return Results.NotFound();
    using var db=OpenDb(); using var cmd=db.CreateCommand();
    cmd.CommandText="SELECT video FROM clips WHERE camera=$c AND name=$n"; cmd.Parameters.AddWithValue("$c",id); cmd.Parameters.AddWithValue("$n",name);
    c.Response.Headers.CacheControl="no-store";
    return cmd.ExecuteScalar() is byte[] bytes ? Results.File(bytes,"video/mp4",enableRangeProcessing:true) : Results.NotFound();
}).RequireAuthorization();
app.MapPost("/api/cameras/{id}/clips/{name}/delete", (HttpContext c,string id,string name) => {
    if (!Owns(UserId(c),id)) return Results.NotFound();
    using var db=OpenDb(); using var cmd=db.CreateCommand();
    cmd.CommandText="DELETE FROM clips WHERE camera=$c AND name=$n"; cmd.Parameters.AddWithValue("$c",id); cmd.Parameters.AddWithValue("$n",name);
    return cmd.ExecuteNonQuery()==1 ? Results.NoContent() : Results.NotFound();
}).RequireAuthorization();
app.MapPost("/api/cameras/{id}/voice", async (HttpContext c,string id) => {
    if (!Owns(UserId(c),id)) return Results.NotFound();
    if(c.Request.ContentLength is not long size || size is < 1 or > 262144) return Results.BadRequest();
    byte[] data=new byte[(int)size]; await c.Request.Body.ReadExactlyAsync(data);
    var state=frames.GetOrAdd(id,_=>new FrameState());
    lock(state){state.Voice=data;state.VoiceTime=Now();}
    return Results.NoContent();
}).RequireAuthorization();
app.MapGet("/api/device/voice", (HttpContext c) => {
    var id=DeviceId(c); if(id==null) return Results.Unauthorized();
    if(!frames.TryGetValue(id,out var state)) return Results.NoContent();
    lock(state){var data=state.Voice;state.Voice=null;
        c.Response.Headers.CacheControl="no-store";
        return data!=null && Now()-state.VoiceTime<15 ? Results.Bytes(data) : Results.NoContent();}
});
// ======================== SUPER ADMIN ENDPOINTS ========================

var apkPath = Path.Combine(app.Environment.ContentRootPath, "data", "MotionCam.apk");
app.MapGet("/api/app-release", () => new { available = File.Exists(apkPath) });
app.MapGet("/downloads/MotionCam.apk", (HttpContext context) => {
    context.Response.Headers.CacheControl = "no-store";
    return File.Exists(apkPath)
        ? Results.File(File.Open(apkPath, FileMode.Open, FileAccess.Read, FileShare.Read | FileShare.Delete),
            "application/vnd.android.package-archive", "MotionCam.apk", enableRangeProcessing: true)
        : Results.NotFound();
});
app.MapPost("/api/admin/app-release", async (HttpContext context) => {
    if (!context.User.IsInRole("admin")) return Results.Forbid();
    const long limit = 128 * 1024 * 1024;
    if (context.Request.ContentLength > limit) return Results.StatusCode(413);
    var feature = context.Features.Get<Microsoft.AspNetCore.Http.Features.IHttpMaxRequestBodySizeFeature>();
    if (feature is { IsReadOnly: false }) feature.MaxRequestBodySize = limit;
    var temp = apkPath + "." + Guid.NewGuid().ToString("N");
    try {
        await using (var stream = new FileStream(temp, FileMode.CreateNew, FileAccess.ReadWrite, FileShare.None)) {
            await context.Request.Body.CopyToAsync(stream, context.RequestAborted);
            stream.Position = 0;
            using var archive = new System.IO.Compression.ZipArchive(stream, System.IO.Compression.ZipArchiveMode.Read);
            if (archive.GetEntry("AndroidManifest.xml") is not { Length: > 0 })
                return Results.BadRequest();
        }
        File.Move(temp, apkPath, true);
        return Results.NoContent();
    } catch (InvalidDataException) { return Results.BadRequest(); }
    finally { File.Delete(temp); }
}).RequireAuthorization();

app.MapGet("/api/admin/users", (HttpContext c) => {
    if (!c.User.IsInRole("admin")) return Results.Forbid();
    using var db = OpenDb();
    using var q = db.CreateCommand();
    q.CommandText = """
        SELECT u.id, u.username, u.admin, u.disabled, COUNT(c.id),
               SUM(CASE WHEN $now - c.last_seen < 15 THEN 1 ELSE 0 END)
        FROM users u
        LEFT JOIN cameras c ON c.owner = u.id
        GROUP BY u.id
        ORDER BY u.admin DESC, u.username ASC
    """;
    q.Parameters.AddWithValue("$now", Now());
    using var r = q.ExecuteReader();
    var list = new List<object>();
    while (r.Read()) {
        list.Add(new {
            id = r.GetInt64(0),
            username = r.GetString(1),
            admin = r.GetInt32(2) != 0,
            disabled = r.GetInt32(3) != 0,
            cameras = r.GetInt32(4),
            onlineCameras = r.IsDBNull(5) ? 0 : r.GetInt32(5)
        });
    }
    return Results.Ok(list);
}).RequireAuthorization();

app.MapPost("/api/admin/users", (HttpContext c, AdminCreateUserInput input) => {
    if (!c.User.IsInRole("admin")) return Results.Forbid();
    var username = input.Username?.Trim() ?? "";
    var password = input.Password ?? "";
    if (username.Length is < 3 or > 64 || !username.All(ch => char.IsAsciiLetterOrDigit(ch) || ch is '_' or '-' or '.'))
        return Results.BadRequest(new { error = "نام کاربری باید بین ۳ تا ۶۴ نویسه و فقط شامل حروف انگلیسی، عدد یا . _ - باشد." });
    if (password.Length is < 6 or > 256)
        return Results.BadRequest(new { error = "رمز عبور باید حداقل ۶ کاراکتر باشد." });

    using var db = OpenDb();
    try {
        using var insert = db.CreateCommand();
        insert.CommandText = "INSERT INTO users(username,password,admin,disabled) VALUES($n,$p,0,0)";
        insert.Parameters.AddWithValue("$n", username);
        insert.Parameters.AddWithValue("$p", passwordHasher.HashPassword(username, password));
        insert.ExecuteNonQuery();
        return Results.Ok(new { ok = true });
    } catch (SqliteException e) when (e.SqliteErrorCode == 19) {
        return Results.Conflict(new { error = "این نام کاربری قبلاً ثبت شده است." });
    }
}).RequireAuthorization();

app.MapPost("/api/admin/users/{id:long}/status", (HttpContext c, long id, UserStatusInput input) => {
    if (!c.User.IsInRole("admin")) return Results.Forbid();
    if (id == UserId(c)) return Results.BadRequest(new { error = "نمی‌توانید حساب خودتان را مسدود کنید." });
    using var db = OpenDb();
    using var q = db.CreateCommand();
    q.CommandText = "UPDATE users SET disabled=$d WHERE id=$i AND admin=0";
    q.Parameters.AddWithValue("$d", input.Disabled ? 1 : 0);
    q.Parameters.AddWithValue("$i", id);
    return q.ExecuteNonQuery() == 1 ? Results.Ok(new { ok = true }) : Results.NotFound(new { error = "کاربر یافت نشد یا مدیرکل است." });
}).RequireAuthorization();

app.MapPost("/api/admin/users/{id:long}/password", (HttpContext c, long id, AdminResetPasswordInput input) => {
    if (!c.User.IsInRole("admin")) return Results.Forbid();
    var password = input.Password ?? "";
    if (password.Length is < 6 or > 256)
        return Results.BadRequest(new { error = "رمز عبور جدید باید حداقل ۶ کاراکتر باشد." });

    using var db = OpenDb();
    using var find = db.CreateCommand();
    find.CommandText = "SELECT username FROM users WHERE id=$i";
    find.Parameters.AddWithValue("$i", id);
    var username = find.ExecuteScalar() as string;
    if (username is null) return Results.NotFound(new { error = "کاربر پیدا نشد." });

    using var q = db.CreateCommand();
    q.CommandText = "UPDATE users SET password=$p WHERE id=$i";
    q.Parameters.AddWithValue("$p", passwordHasher.HashPassword(username, password));
    q.Parameters.AddWithValue("$i", id);
    q.ExecuteNonQuery();
    return Results.Ok(new { ok = true });
}).RequireAuthorization();

app.MapPost("/api/admin/users/{id:long}/delete", (HttpContext c, long id) => {
    if (!c.User.IsInRole("admin")) return Results.Forbid();
    if (id == UserId(c)) return Results.BadRequest(new { error = "نمی‌توانید حساب خودتان را حذف کنید." });

    using var db = OpenDb();
    using var target = db.CreateCommand();
    target.CommandText = "SELECT COUNT(*) FROM users WHERE id=$id AND admin=0";
    target.Parameters.AddWithValue("$id", id);
    if (Convert.ToInt64(target.ExecuteScalar()) != 1) return Results.NotFound();
    using var camCmd = db.CreateCommand();
    camCmd.CommandText = "SELECT id FROM cameras WHERE owner=$u";
    camCmd.Parameters.AddWithValue("$u", id);
    using (var r = camCmd.ExecuteReader()) {
        while (r.Read()) frames.TryRemove(r.GetString(0), out _);
    }

    using var delCams = db.CreateCommand();
    delCams.CommandText = "DELETE FROM cameras WHERE owner=$u";
    delCams.Parameters.AddWithValue("$u", id);
    delCams.ExecuteNonQuery();

    using var q = db.CreateCommand();
    q.CommandText = "DELETE FROM users WHERE id=$i AND admin=0";
    q.Parameters.AddWithValue("$i", id);
    return q.ExecuteNonQuery() == 1 ? Results.Ok(new { ok = true }) : Results.NotFound(new { error = "کاربر یافت نشد یا سوپر ادمین است." });
}).RequireAuthorization();

app.Run();

record AccountInput(string? Username, string? Password);
record AdminCreateUserInput(string? Username, string? Password);
record AdminResetPasswordInput(string? Password);
record ChangePasswordInput(string? CurrentPassword, string? NewPassword);
record CameraInput(string? Name, string? ServerUrl);
record RotateInput(string? ServerUrl);
record QrBuildInput(string? ServerUrl, string? Name, string? Token);
record SettingsInput(int Threshold, int TailSeconds);
record UserStatusInput(bool Disabled);
record Quota(int Mib);
sealed class FrameState { public byte[]? Image,Voice; public string? Motion; public long LastViewer, LastFrame,VoiceTime,MotionTime; }
