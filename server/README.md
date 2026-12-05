# سرور دوربین حرکت (Node.js / TypeScript)

این سرویس با Node.js 22 و Express اجرا می‌شود و از اتصال خروجی دوربین استفاده می‌کند؛ برای تلفن همراه به IP عمومی یا انتقال پورت روی گوشی نیازی نیست. برنامهٔ اندروید باید هنگام استفاده از دوربین در حال پایش باشد. فقط زمانی که مالک در پنل روی «نمایش زنده» بزند، فریم تصویر ارسال می‌شود.

## ساخت و اجرا با Docker

از داخل پوشهٔ `server`:

```powershell
cd server
docker build -t motioncam-backend:v2 .
docker run -d --name motioncam-backend -p 5080:5080 motioncam-backend:v2
```

یا با Docker Compose:

```powershell
cd server
docker compose up -d --build
```

## اجرای مستقیم با Node.js

```powershell
cd server
npm install
npm run build
npm test
npm start
```

سپس پنل محلی `http://127.0.0.1:5080` را باز کنید (در محیط AI Studio سرور روی پورت `3000` اجرا می‌شود). اگر `MOTIONCAM_ADMIN_PASSWORD` تنظیم نشده باشد، در اولین ورود از طریق فرم راه‌اندازی پنل (یا از اپلیکیشن اندروید) حساب سوپر ادمین ایجاد می‌شود و پس از آن فرم راه‌اندازی برای همیشه قفل خواهد شد.

## آزمایش

```powershell
.\server\tests\smoke.ps1
```
