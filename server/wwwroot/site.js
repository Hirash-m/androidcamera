'use strict';
let csrf='',me=null,cameras=[],users=[],suggestedUrl='',pair=null,qrObjectUrl=null,refreshing=false;
const timers=new Map(),el=id=>document.getElementById(id);
function message(text){el('message').textContent=text;el('message').hidden=false;}
api('/api/app-release').then(info=>{el('downloadApk').hidden=!info.available;}).catch(()=>{});
el('apkForm').onsubmit=async event=>{
  event.preventDefault();
  const file=el('apkFile').files[0],status=el('apkStatus'),submit=el('apkForm').querySelector('button');
  if(!file||!file.name.toLowerCase().endsWith('.apk')||file.size>128*1024*1024){status.textContent='یک فایل APK تا ۱۲۸ مگابایت انتخاب کنید.';return;}
  submit.disabled=true;status.textContent='در حال بارگذاری…';
  try{
    const response=await fetch('/api/admin/app-release',{method:'POST',headers:{'X-CSRF-TOKEN':csrf,'Content-Type':'application/vnd.android.package-archive'},body:file});
    if(!response.ok)throw new Error(response.status===400?'فایل APK پذیرفته نشد.':'بارگذاری ناموفق بود: '+response.status);
    el('downloadApk').hidden=false;el('apkForm').reset();status.textContent='نسخهٔ جدید برای دانلود عمومی منتشر شد.';
  }catch(error){status.textContent=error.message;}finally{submit.disabled=false;}
};
async function api(path,method='GET',data){
  const options={method,credentials:'same-origin',cache:'no-store',headers:{}};
  if(method!=='GET'){options.headers['X-CSRF-TOKEN']=csrf;options.headers['Content-Type']='application/json';options.body=JSON.stringify(data||{});}
  const r=await fetch(path,options),text=await r.text();let body=null;try{body=text?JSON.parse(text):null;}catch{}
  if(!r.ok)throw new Error(body?.error||'خطای ارتباط: '+r.status);return body;
}
function button(text,fn,style='secondary'){const b=document.createElement('button');b.type='button';b.textContent=text;b.className='btn '+style;b.onclick=()=>Promise.resolve().then(fn).catch(e=>message(e.message));return b;}
function tab(admin){el('camerasView').hidden=admin;el('adminView').hidden=!admin||!me?.admin;el('tabCamerasBtn').classList.toggle('active',!admin);el('tabUsersBtn').classList.toggle('active',admin);}
function render(){el('auth').hidden=!!me;el('dashboard').hidden=!me;el('session').hidden=!me;el('navTabs').hidden=!me?.admin;el('statUsersCard').hidden=!me?.admin;if(me){el('who').textContent=me.username;el('roleBadge').textContent=me.admin?'سوپرادمین':'کاربر';}tab(false);}
async function start(){const info=await api('/api/csrf');csrf=info.token;suggestedUrl=info.suggestedUrl;try{me=await api('/api/me');}catch{me=null;}render();if(me)await refresh();}
el('authForm').onsubmit=async e=>{e.preventDefault();try{await api('/api/login','POST',{username:el('username').value,password:el('password').value});el('password').value='';await start();}catch(err){message(err.message);}};
el('logout').onclick=async()=>{try{await api('/api/logout','POST');for(const id of timers.keys())stop(id);closePair();cameras=[];users=[];el('cameras').replaceChildren();el('users').replaceChildren();await start();}catch(e){message(e.message);}};
el('tabCamerasBtn').onclick=()=>tab(false);el('tabUsersBtn').onclick=()=>tab(true);el('refreshBtn').onclick=()=>refresh().catch(e=>message(e.message));
el('newCamera').onclick=()=>{el('cameraServerUrl').value=suggestedUrl;el('cameraDialog').showModal();};el('cancelCamera').onclick=()=>el('cameraDialog').close();
function serverUrl(raw){const u=new URL(raw);if(!(u.protocol==='https:'||(u.protocol==='http:'&&u.origin===location.origin))||u.username||u.password||u.search||u.hash||u.pathname!=='/')throw new Error('آدرس HTTPS یا آدرس HTTP همین پنل را بدون مسیر وارد کنید.');return u.origin;}
function drawQr(svg){if(qrObjectUrl)URL.revokeObjectURL(qrObjectUrl);qrObjectUrl=URL.createObjectURL(new Blob([svg],{type:'image/svg+xml'}));const img=document.createElement('img');img.src=qrObjectUrl;img.alt='QR اتصال دوربین';el('qrContainer').replaceChildren(img);}
function showPair(result){pair=result;el('pairToken').value=result.token;el('pairCameraName').value=result.name;el('pairServerUrl').value=result.serverUrl;drawQr(result.qrSvg);el('pairDialog').showModal();}
function clearPair(){pair=null;el('pairToken').value='';el('pairCameraName').value='';el('pairServerUrl').value='';el('qrContainer').replaceChildren();if(qrObjectUrl)URL.revokeObjectURL(qrObjectUrl);qrObjectUrl=null;}
function closePair(){el('pairDialog').close();clearPair();}el('closePair').onclick=closePair;el('pairDialog').addEventListener('close',clearPair);
async function copy(text){try{await navigator.clipboard.writeText(text);message('کپی شد');}catch{message('مرورگر اجازهٔ کپی نداد؛ متن کلید را انتخاب و کپی کنید.');el('pairToken').select();}}
el('copyToken').onclick=()=>copy(el('pairToken').value);el('copyAllConfig').onclick=()=>{if(pair)copy(JSON.stringify({url:pair.serverUrl,name:pair.name,token:pair.token}));};
el('updateQrUrl').onclick=async()=>{try{if(!pair)return;const url=serverUrl(el('pairServerUrl').value),result=await api('/api/cameras/qr','POST',{serverUrl:url,name:pair.name,token:pair.token});pair.serverUrl=url;drawQr(result.qrSvg);}catch(e){message(e.message);}};
el('cameraForm').onsubmit=async e=>{e.preventDefault();try{const result=await api('/api/cameras','POST',{name:el('cameraName').value,serverUrl:serverUrl(el('cameraServerUrl').value)});el('cameraDialog').close();el('cameraName').value='';showPair(result);await refresh();}catch(err){message(err.message);}};
function stop(id){const s=timers.get(id);if(!s)return;s.alive=false;clearTimeout(s.timer);s.controller?.abort();timers.delete(id);if(s.url)URL.revokeObjectURL(s.url);s.img.removeAttribute('src');s.img.hidden=true;s.placeholder.hidden=false;s.play.textContent='نمایش زنده';}
function watch(cam,img,placeholder,play){
  if(timers.has(cam.id)){stop(cam.id);return;}const s={alive:true,img,placeholder,play};timers.set(cam.id,s);play.textContent='توقف نمایش';placeholder.textContent='در انتظار تصویر دوربین…';
  const tick=async()=>{if(!s.alive)return;try{s.controller=new AbortController();const r=await fetch('/api/cameras/'+encodeURIComponent(cam.id)+'/frame',{cache:'no-store',credentials:'same-origin',signal:s.controller.signal});
    if(r.status===200){const blob=await r.blob();if(!s.alive)return;const url=URL.createObjectURL(blob);if(s.url)URL.revokeObjectURL(s.url);s.url=url;img.src=url;img.hidden=false;placeholder.hidden=true;}else if(r.status!==204)throw new Error('دسترسی به تصویر قطع شد');
  }catch(e){if(s.alive){message(e.message);stop(cam.id);}return;}if(s.alive)s.timer=setTimeout(tick,350);};tick();
}
const alarmCameras=new Set(),seenMotion=new Map();
let alarmAudio;
function checkMotion(items){
  for(const camera of items){
    if(!camera.motion||seenMotion.get(camera.id)===camera.motion)continue;
    seenMotion.set(camera.id,camera.motion);
    if(!alarmCameras.has(camera.id))continue;
    message('تحریک حسگر: '+camera.name);
    if(alarmAudio?.state!=='running')continue;
    const start=alarmAudio.currentTime, tone=alarmAudio.createOscillator(), volume=alarmAudio.createGain();
    tone.connect(volume);volume.connect(alarmAudio.destination);volume.gain.value=0.14;
    for(let pulse=0;pulse<3;pulse++){tone.frequency.setValueAtTime(650,start+pulse*0.4);tone.frequency.linearRampToValueAtTime(1100,start+pulse*0.4+0.3);}
    volume.gain.linearRampToValueAtTime(0,start+1.2);tone.start(start);tone.stop(start+1.2);
  }
}
function cameraCard(cam){
  const card=document.createElement('article');card.className='card camera';const top=document.createElement('div');top.className='camera-top';const title=document.createElement('h2');title.textContent=cam.name;
  const badge=document.createElement('span');badge.className='badge'+(cam.online?' online':'');badge.textContent=cam.online?'آنلاین':'آفلاین';top.append(title,badge);
  const preview=document.createElement('div');preview.className='preview';const placeholder=document.createElement('span');placeholder.textContent='نمایش زنده هنوز آغاز نشده است';const img=document.createElement('img');img.alt='تصویر زنده';img.hidden=true;preview.append(placeholder,img);
  const actions=document.createElement('div');actions.className='actions';const play=button('نمایش زنده',()=>watch(cam,img,placeholder,play),'primary');play.disabled=!cam.online;actions.append(play);
  let angle=0,scale=1;
  function sizeImage(){
    const turned=angle%180!==0;
    img.style.width=turned?'100cqh':'100%';img.style.height=turned?'100cqw':'100%';
    img.style.transform='rotate('+angle+'deg) scale('+scale+')';
  }
  preview.style.containerType='size';preview.style.position='relative';img.style.position='absolute';
  const zoom=button('بزرگ‌نمایی: ۱×',()=>{scale=scale===3?1:scale+1;sizeImage();zoom.textContent='بزرگ‌نمایی: '+scale.toLocaleString('fa-IR')+'×';});
  actions.append(button('چرخش ۹۰°',()=>{angle=(angle+90)%360;sizeImage();}),zoom);
  if(preview.requestFullscreen)actions.append(button('تمام‌صفحه',()=>preview.requestFullscreen()));
  const alarmLabel=()=>alarmCameras.has(cam.id)?'خاموش کردن هشدار پنل':'فعال کردن هشدار پنل';
  const alarm=button(alarmLabel(),async()=>{
    if(alarmCameras.has(cam.id))alarmCameras.delete(cam.id);
    else{alarmAudio??=new (window.AudioContext||window.webkitAudioContext)();await alarmAudio.resume();alarmCameras.add(cam.id);}
    alarm.textContent=alarmLabel();alarm.setAttribute('aria-pressed',String(alarmCameras.has(cam.id)));
  });alarm.setAttribute('aria-pressed',String(alarmCameras.has(cam.id)));actions.append(alarm);
  const meta=document.createElement('p');meta.className='meta';meta.textContent=cam.allowRemote?'تغییر تنظیمات از سرور مجاز است':'تغییر تنظیمات از سرور در گوشی غیرفعال است';const settings=document.createElement('div');settings.className='settings row';
  function input(text,value,max){const label=document.createElement('label');label.textContent=text;const field=document.createElement('input');field.type='number';field.min=1;field.max=max;field.step=1;field.value=value;label.append(field);settings.append(label);return field;}
  const threshold=input('آستانهٔ حرکت (۰٫۱٪)',cam.threshold,200),tail=input('ادامهٔ ضبط (ثانیه)',cam.tailSeconds,86400);
  const save=button('اعمال',async()=>{if(!threshold.checkValidity()||!tail.checkValidity()||!threshold.value||!tail.value)throw new Error('مقدار تنظیمات معتبر نیست');await api('/api/cameras/'+cam.id+'/settings','POST',{threshold:Number(threshold.value),tailSeconds:Number(tail.value)});message('تنظیمات برای دوربین ارسال شد');});save.disabled=!cam.online||!cam.allowRemote;settings.append(save);
  const tools=document.createElement('div');tools.className='actions';tools.append(button('تغییر نام',async()=>{const name=prompt('نام جدید دوربین',cam.name);if(name===null)return;await api('/api/cameras/'+cam.id+'/rename','POST',{name});await refresh();}));
  const path='/api/cameras/'+encodeURIComponent(cam.id);
  const archive=document.createElement('div');
  const loadClips=async()=>{const names=await api(path+'/clips');archive.replaceChildren();if(!names.length)archive.textContent='هنوز فیلمی روی سرور ذخیره نشده است.';
    for(const name of names){const row=document.createElement('p'),link=document.createElement('a');link.href=path+'/clips/'+encodeURIComponent(name);link.target='_blank';link.rel='noopener';link.textContent=new Date(Number(name.split('_')[1])).toLocaleString('fa-IR');row.append(link,button('حذف فیلم',async()=>{if(confirm('این فیلم از سرور حذف شود؟')){await api(link.pathname+'/delete','POST');await loadClips();}}));archive.append(row);}
  };
  tools.append(button('فیلم‌های سرور',loadClips));settings.after(archive);tools.append(archive);
  const talk=button('ارسال پیام صوتی (۵ ثانیه)',async()=>{
    if(!navigator.mediaDevices?.getUserMedia || !window.MediaRecorder)throw new Error('برای میکروفون، پنل را در مرورگر سازگار و با HTTPS باز کنید.');
    talk.disabled=true;let stream;
    try{stream=await navigator.mediaDevices.getUserMedia({audio:true});
      const mimeType=['audio/mp4','audio/webm;codecs=opus'].find(type=>MediaRecorder.isTypeSupported(type));if(!mimeType)throw new Error('قالب صوتی پشتیبانی نمی‌شود');
      const recorder=new MediaRecorder(stream,{mimeType,audioBitsPerSecond:32000}),parts=[];
      recorder.ondataavailable=event=>parts.push(event.data);
      await new Promise((resolve,reject)=>{const timer=setTimeout(()=>{if(recorder.state==='recording')recorder.stop();},5000);recorder.onstop=()=>{clearTimeout(timer);resolve();};recorder.onerror=()=>{clearTimeout(timer);reject(new Error('ضبط صدا ناموفق بود'));};recorder.start();talk.textContent='در حال ضبط…';});
      const response=await fetch(path+'/voice',{method:'POST',headers:{'X-CSRF-TOKEN':csrf},body:new Blob(parts,{type:mimeType})});if(!response.ok)throw new Error('ارسال صدا ناموفق بود');message('پیام صوتی ارسال شد');
    }finally{stream?.getTracks().forEach(track=>track.stop());talk.disabled=!cam.online;talk.textContent='ارسال پیام صوتی (۵ ثانیه)';}
  });talk.disabled=!cam.online;tools.append(talk);
  tools.append(button('کلید و QR جدید',async()=>{if(!confirm('کلید قبلی فوراً غیرفعال می‌شود. ادامه می‌دهید؟'))return;const raw=prompt('آدرس HTTPS قابل دسترس برای گوشی',suggestedUrl);if(raw===null)return;const result=await api('/api/cameras/'+cam.id+'/rotate','POST',{serverUrl:serverUrl(raw)});stop(cam.id);showPair(result);await refresh();}));
  tools.append(button('حذف',async()=>{if(!confirm('این دوربین حذف شود؟'))return;await api('/api/cameras/'+cam.id+'/delete','POST');stop(cam.id);await refresh();}));card.append(top,preview,actions,meta,settings,tools);return card;
}
function renderUsers(){el('users').replaceChildren(...users.filter(u=>u.username.toLowerCase().includes(el('userSearch').value.toLowerCase())).map(u=>{
  const tr=document.createElement('tr');for(const value of [u.id,u.username,u.admin?'سوپرادمین':'کاربر',u.disabled?'مسدود':'فعال',`${u.cameras} (${u.onlineCameras})`]){const td=document.createElement('td');td.textContent=value;tr.append(td);}
  const td=document.createElement('td');td.className='actions';if(!u.admin){td.append(button(u.disabled?'فعال‌سازی':'مسدود کردن',async()=>{await api('/api/admin/users/'+u.id+'/status','POST',{disabled:!u.disabled});await refresh();}));td.append(button('تغییر رمز',()=>{el('resetUserId').value=u.id;el('resetPassTitle').textContent='رمز جدید برای '+u.username;el('resetPassDialog').showModal();}));td.append(button('حذف',async()=>{if(!confirm('حساب '+u.username+' و دوربین‌های آن حذف شوند؟'))return;await api('/api/admin/users/'+u.id+'/delete','POST');await refresh();}));}else td.textContent='مدیر سامانه';tr.append(td);return tr;
}));}
async function refresh(){if(refreshing||!me)return;refreshing=true;try{const next=await api('/api/cameras'),key=x=>JSON.stringify(x.map(y=>[y.id,y.name,y.online,y.allowRemote]));checkMotion(next);if(key(next)!==key(cameras)||!el('cameras').children.length){for(const id of timers.keys())stop(id);cameras=next;el('cameras').replaceChildren(...next.map(cameraCard));}el('empty').hidden=!!next.length;el('statTotalCameras').textContent=next.length;el('statOnlineCameras').textContent=next.filter(x=>x.online).length;el('statServerUrl').textContent=suggestedUrl;if(me.admin){users=await api('/api/admin/users');el('statTotalUsers').textContent=users.length;renderUsers();}}finally{refreshing=false;}}
el('newUserBtn').after(button('سقف کل آرشیو',async()=>{const current=await api('/api/admin/quota'),entry=prompt('حداکثر فضای کل فیلم‌ها (مبی‌بایت)',current);if(entry===null)return;await api('/api/admin/quota','POST',{mib:Number(entry)});message('سقف فضای آرشیو ذخیره شد');}));
el('userSearch').oninput=renderUsers;el('newUserBtn').onclick=()=>{if(me?.admin)el('userDialog').showModal();};el('cancelUser').onclick=()=>el('userDialog').close();
el('userForm').onsubmit=async e=>{e.preventDefault();try{await api('/api/admin/users','POST',{username:el('newUsername').value,password:el('newUserPassword').value});el('userForm').reset();el('userDialog').close();await refresh();message('کاربر ساخته شد');}catch(err){message(err.message);}};
el('cancelResetPass').onclick=()=>el('resetPassDialog').close();el('resetPassForm').onsubmit=async e=>{e.preventDefault();try{await api('/api/admin/users/'+el('resetUserId').value+'/password','POST',{password:el('resetUserPassword').value});el('resetPassForm').reset();el('resetPassDialog').close();message('رمز تغییر کرد');}catch(err){message(err.message);}};
el('changePassBtn').onclick=()=>el('myPassDialog').showModal();el('cancelMyPass').onclick=()=>el('myPassDialog').close();el('myPassForm').onsubmit=async e=>{e.preventDefault();try{await api('/api/me/password','POST',{currentPassword:el('currentPassInput').value,newPassword:el('newPassInput').value});el('myPassForm').reset();el('myPassDialog').close();message('رمز تغییر کرد');}catch(err){message(err.message);}};
for(const id of ['userDialog','resetPassDialog','myPassDialog'])el(id).addEventListener('close',()=>el(id).querySelector('form').reset());
setInterval(()=>{if(me&&(!document.hidden||alarmCameras.size))refresh().catch(e=>message(e.message));},5000);document.addEventListener('visibilitychange',()=>{if(document.hidden)for(const id of timers.keys())stop(id);});start().catch(e=>message(e.message));
