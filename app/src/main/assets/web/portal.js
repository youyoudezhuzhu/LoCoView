(function(){
'use strict';

var LS_UID='lv_uid', LS_NICK='lv_nick', LS_AV='lv_avatar', SS_SID='lv_tab_sid', SS_ORIGIN='lv_tab_origin';
var LS_PEERS='lv_portal_peers';
var LS_MODE='lv_dm_mode', LS_OPACITY='lv_dm_opacity', LS_FONT='lv_dm_font';
var LS_FIT='lv_video_fit', LS_ZOOM='lv_video_zoom';
var AVATARS=['🐼','🦊','🐱','🐶','🐨','🐯','🦁','🐮','🐷','🐸','🐵','🐰','🦉','🦄','🐙','🐳','🍿','🎬','🎧','🎮','☕','🍜','🌙','⭐️'];
var FIT_LABELS={contain:'适应',cover:'填充',fill:'拉伸'};
var ZOOM_PRESETS=[100,125,150,175,200];

var S={
  joined:false, sid:'', apiOrigin:location.origin, roomOrigin:'', directMode:false,
  peers:[], failoverActive:false, peerCount:1, pollFails:0, failingOver:false,
  streamGen:0, inRoomSettings:false, room:null, self:null, video:null, chat:[],
  mode:'live', opacity:80, fontSize:22, myAvatar:'🐼', myName:'浏览器观众', uid:'', lastChat:'',
  fit:'contain', zoom:100, roomsKey:'', latency:null,
  started:false, starting:false, needTap:false, pendingJoin:null, pollTimer:null
};

var chatlist=document.getElementById('chatlist');
var modal=document.getElementById('modal');
var modalErr=document.getElementById('modalErr');

// Artplayer 实例与内部挂载引用
var art=null;
var video=null;
var danmakuEl=null;
var dmVerifyEl=null,dmVerifyBarEl=null,dmVerifyLines=[],dmVerifyHudEl=null;
var dmVerifyOn=false,dmVerifyRaf=0,dmVerifyStartTs=0,dmVerifyPrevTs=0;
var dmVerifyStats={active:false,hz:0,avgMs:0,maxMs:0,p95Ms:0,janks:0,samples:[]};
var overlayEl=null;
var waitTitleEl=null;
var waitTextEl=null;
var waitSpinEl=null;
var roomNameTopEl=null;
var roomMetaTopEl=null;
var livePillEl=null;
var dmBtnEl=null;

function $(id){return document.getElementById(id)}
function esc(s){return String(s==null?'':s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;')}
function buildOrigin(host,port){
  if(!host||!port||port<=0)return '';
  var h=String(host).trim().replace(/^\[|\]$/g,'');
  if(!h||h.indexOf('%')>=0||/^fe80:/i.test(h))return '';
  return 'http://'+(h.indexOf(':')>=0?'['+h+']':h)+':'+port;
}
function isValidOrigin(o){return typeof o==='string'&&/^https?:\/\/[^\/\s]+$/i.test(o)}
function setRoomSession(id,origin){
  S.sid=id||'';
  S.roomOrigin=S.sid?(origin||S.apiOrigin||location.origin):'';
  try{
    if(S.sid){
      sessionStorage.setItem(SS_SID,S.sid);
      sessionStorage.setItem(SS_ORIGIN,S.roomOrigin);
    }else{
      sessionStorage.removeItem(SS_SID);
      sessionStorage.removeItem(SS_ORIGIN);
    }
  }catch(e){}
}
function authHeaders(extra){
  var h={};
  if(extra){for(var k in extra){if(Object.prototype.hasOwnProperty.call(extra,k))h[k]=extra[k]}}
  if(S.sid) h['X-LV-SID']=S.sid;
  return h;
}
function mergePeers(incoming){
  var seen={}, next=[];
  function add(o){
    if(isValidOrigin(o)&&!seen[o]){seen[o]=true;next.push(o)}
  }
  add(S.apiOrigin);
  add(location.origin);
  (incoming||[]).forEach(function(p){
    if(typeof p==='string') add(p);
    else if(p&&p.origin) add(p.origin);
    else if(p&&p.host&&p.port) add(buildOrigin(p.host,p.port));
  });
  (S.peers||[]).forEach(add);
  S.peers=next.slice(0,16);
  try{localStorage.setItem(LS_PEERS,JSON.stringify(S.peers))}catch(e){}
}
function updateMeshPill(){
  var el=$('meshPill'); if(!el)return;
  var n=Math.max(1,S.peerCount||S.peers.length||1);
  var text=S.failoverActive
    ?('已切换至备用节点 · 局域网 '+n+' 个在线节点')
    :('仅同一局域网 · 去中心化 · '+n+' 个在线节点');
  el.innerHTML='<span class="dot"></span>'+esc(text);
}
function randomId(){
  if(window.crypto&&crypto.randomUUID) return crypto.randomUUID();
  var a=new Uint8Array(16); crypto.getRandomValues(a);
  return Array.prototype.map.call(a,function(b){return ('0'+b.toString(16)).slice(-2)}).join('');
}

// ── 身份与本地偏好 ──────────────────────────────────────
function loadIdentity(){
  try{
    S.sid=sessionStorage.getItem(SS_SID)||'';
    var savedOrigin=sessionStorage.getItem(SS_ORIGIN)||'';
    S.roomOrigin=isValidOrigin(savedOrigin)?savedOrigin:'';
    var savedPeers=JSON.parse(localStorage.getItem(LS_PEERS)||'[]');
    if(Array.isArray(savedPeers)) mergePeers(savedPeers);
    else mergePeers([]);
    S.uid=localStorage.getItem(LS_UID)||''; if(!S.uid){S.uid=randomId();localStorage.setItem(LS_UID,S.uid)}
    S.myName=localStorage.getItem(LS_NICK)||('浏览器'+(Math.floor(Math.random()*900)+100));
    S.myAvatar=localStorage.getItem(LS_AV)||AVATARS[0];
    S.mode=localStorage.getItem(LS_MODE)||'live';
    S.opacity=parseInt(localStorage.getItem(LS_OPACITY)||'80',10);
    S.fontSize=parseInt(localStorage.getItem(LS_FONT)||'22',10);
    var savedFit=localStorage.getItem(LS_FIT);
    if(savedFit&&FIT_LABELS[savedFit]) S.fit=savedFit;
    var savedZoom=parseInt(localStorage.getItem(LS_ZOOM)||'100',10);
    if(!isNaN(savedZoom)) S.zoom=Math.max(100,Math.min(200,savedZoom));
  }catch(e){S.uid=S.uid||randomId();mergePeers([])}
  if(!localStorage.getItem(LS_NICK)){try{localStorage.setItem(LS_NICK,S.myName)}catch(e){}}
  if(!localStorage.getItem(LS_AV)){try{localStorage.setItem(LS_AV,S.myAvatar)}catch(e){}}
  renderIdentity(); renderSettings(); applyDanmakuMode(); updateMeshPill();
  $('nickInput').value=S.myName;
}
function renderIdentity(){
  $('myAvatar').textContent=S.myAvatar; $('myName').textContent=S.myName;
  $('setAvatar').textContent=S.myAvatar;
}
function syncAvatarSelection(){
  $('avatarGrid').querySelectorAll('button').forEach(function(b){
    b.classList.toggle('on',b.textContent===S.myAvatar);
  });
}
function renderSettings(){
  var g=$('avatarGrid'); g.innerHTML='';
  AVATARS.forEach(function(a){
    var b=document.createElement('button'); b.textContent=a;
    b.onclick=function(){S.myAvatar=a;renderIdentity();syncAvatarSelection()};
    g.appendChild(b);
  });
  syncAvatarSelection();
  $('modeSeg').querySelectorAll('button').forEach(function(b){
    b.classList.toggle('on',b.dataset.mode===S.mode);
  });
  $('opacity').value=S.opacity; $('opacityVal').textContent=S.opacity+'%';
  $('fontSize').value=S.fontSize; $('fontSizeVal').textContent=S.fontSize+' px';
  if(danmakuEl) danmakuEl.style.fontSize=S.fontSize+'px';
}
function syncSettingsPanel(){
  if(!art||!art.setting||typeof art.setting.update!=='function')return;
  try{
    art.setting.update({
      name:'lv-set-fit',
      html:'画面裁剪',
      tooltip:FIT_LABELS[S.fit]||'适应',
      selector:[
        {default:S.fit==='contain',html:'适应（完整显示）',label:'适应',value:'contain'},
        {default:S.fit==='cover',html:'填充（裁切黑边）',label:'填充',value:'cover'},
        {default:S.fit==='fill',html:'拉伸（铺满画面）',label:'拉伸',value:'fill'}
      ],
      onSelect:function(item){
        applyFit(item.value,false);
        return item.label||FIT_LABELS[item.value];
      }
    });
    art.setting.update({
      name:'lv-set-zoom',
      html:'画面缩放',
      tooltip:S.zoom+'%',
      range:[S.zoom,100,200,5],
      onChange:function(item){
        var val=item.range[0];
        setZoom(val,true,true);
        return val+'%';
      },
      onRange:function(item){
        var val=item.range[0];
        setZoom(val,false,true);
        return val+'%';
      }
    });
    if(art.template&&art.template.$setting){
      var zoomInput=art.template.$setting.querySelector('.art-setting-item[data-name="lv-set-zoom"] input[type="range"]');
      if(zoomInput) zoomInput.value=String(S.zoom);
    }
    art.setting.update({
      name:'lv-set-dm',
      html:'画面弹幕',
      tooltip:S.mode==='danmaku'?'开启':'关闭',
      switch:S.mode==='danmaku',
      onSwitch:function(item){
        var next=!item.switch;
        S.mode=next?'danmaku':'live';
        try{localStorage.setItem(LS_MODE,S.mode)}catch(e){}
        applyDanmakuMode(true);
        renderSettings();
        return next;
      }
    });
  }catch(e){}
}

function applyDanmakuMode(skipSettingSync){
  if(danmakuEl) danmakuEl.style.display=(S.mode==='danmaku')?'block':'none';
  if(dmBtnEl){
    var on=(S.mode==='danmaku');
    dmBtnEl.classList.toggle('on',on);
    dmBtnEl.textContent=on?'弹幕 开':'弹幕 关';
  }
  if(!skipSettingSync) syncSettingsPanel();
}
function saveIdentity(){
  S.myName=$('nickInput').value.trim()||S.myName;
  try{localStorage.setItem(LS_NICK,S.myName);localStorage.setItem(LS_AV,S.myAvatar)}catch(e){}
  renderIdentity(); renderSettings();
  if(S.joined){roomApi('/api/profile',{nickname:S.myName,avatar:S.myAvatar}).catch(function(){})}
}

// ── HTTP API ────────────────────────────────────────────
function apiAt(origin,path,body,timeoutMs){
  var base=origin||S.apiOrigin||location.origin;
  var sameOrigin=(base===location.origin);
  var url=sameOrigin?path:(base+path);
  var headers=path==='/api/rooms'?{}:authHeaders(body?{'Content-Type':'application/json'}:null);
  var opts={method:body?'POST':'GET',credentials:sameOrigin?'same-origin':'omit',headers:headers};
  if(body){opts.body=JSON.stringify(body)}
  var timer=null;
  if(timeoutMs&&typeof AbortController!=='undefined'){
    var ac=new AbortController();
    opts.signal=ac.signal;
    timer=setTimeout(function(){ac.abort()},timeoutMs);
  }
  return fetch(url,opts).then(function(r){
    if(timer)clearTimeout(timer);
    return r.json().catch(function(){return {}}).then(function(j){j.httpStatus=r.status;return j});
  },function(e){
    if(timer)clearTimeout(timer);
    throw e;
  });
}
function roomApi(path,body){return apiAt(S.roomOrigin||S.apiOrigin,path,body,5000)}

// ── 房间列表 & 去中心化故障转移 ─────────────────────────
function renderRoomsData(j,force){
  if(j&&Array.isArray(j.peers)) mergePeers(j.peers);
  if(j&&j.self&&typeof j.self.peerCount==='number') S.peerCount=j.self.peerCount;
  updateMeshPill();
  var list=(j&&j.rooms)||[]; var box=$('rooms');
  var key=JSON.stringify(list);
  if(!force&&key===S.roomsKey&&box.children.length)return;
  S.roomsKey=key;
  if(!list.length){box.innerHTML='<div class="empty">还没有发现房间。确认房主已开房、设备在同一 Wi-Fi / 热点。</div>';return}
  box.innerHTML='';
  list.forEach(function(r){
    var d=document.createElement('div'); d.className='room';
    var hasDirect=!!(buildOrigin(r.sharerAddress,r.sharerPortalPort)||buildOrigin(r.hostAddress,r.portalPort));
    d.innerHTML='<div class="top"><div class="av">'+esc(r.hostAvatar||'🎬')+'</div><div class="t"><b>'+esc(r.name)+'</b><span>'+esc(r.host||'房主')+' 的放映厅</span></div></div>'+
      '<div class="meta"><span class="tag">'+((r.members||1))+'/'+(r.maxMembers||8)+' 人</span>'+
      (r.sharing?'<span class="tag live">● 正在共享</span>':'<span class="tag">待开始</span>')+
      (r.sharing?'<span class="tag quality">'+esc(r.quality||'')+'</span>':'')+
      (hasDirect?'<span class="tag">⚡ 直连</span>':'')+
      (r.hasPassword?'<span class="tag">🔒 密码</span>':'')+'</div>';
    var go=document.createElement('button'); go.className='go'+(r.open===false?' off':'');
    go.textContent=r.open===false?'已关闭':'加入观看';
    if(r.open!==false) go.onclick=function(){beginJoin(r)};
    d.appendChild(go); box.appendChild(d);
  });
}
function failoverLobby(){
  if(S.failingOver)return Promise.resolve(false);
  var candidates=(S.peers||[]).filter(function(o){return o&&o!==S.apiOrigin});
  if(S.apiOrigin!==location.origin&&candidates.indexOf(location.origin)<0) candidates.unshift(location.origin);
  if(!candidates.length)return Promise.resolve(false);
  S.failingOver=true;
  var idx=0;
  function next(){
    if(idx>=candidates.length){S.failingOver=false;return Promise.resolve(false)}
    var origin=candidates[idx++];
    return apiAt(origin,'/api/rooms',null,2200).then(function(j){
      if(j&&Array.isArray(j.rooms)){
        S.apiOrigin=origin;
        S.failoverActive=(origin!==location.origin);
        S.failingOver=false;
        renderRoomsData(j);
        return true;
      }
      return next();
    }).catch(function(){return next()});
  }
  return next();
}
function loadRooms(force){
  apiAt(S.apiOrigin,'/api/rooms',null,3500).then(function(j){
    if(j&&Array.isArray(j.rooms)){
      renderRoomsData(j,force);
    }else{
      failoverLobby();
    }
  }).catch(function(){
    failoverLobby().then(function(ok){
      if(!ok&&!S.joined){
        var box=$('rooms');
        if(box&&!box.children.length){
          box.innerHTML='<div class="empty">当前入口节点暂时不可达，正在等待其他局域网节点上线…</div>';
        }
      }
    });
  });
}
function preferredJoinOrigins(room){
  var out=[], seen={};
  function add(o,direct){
    if(isValidOrigin(o)&&!seen[o]){seen[o]=true;out.push({origin:o,direct:direct})}
  }
  if(room){
    if(room.sharing&&room.sharerAddress&&room.sharerPortalPort>0){
      add(buildOrigin(room.sharerAddress,room.sharerPortalPort),true);
    }
    if(room.hostAddress&&room.portalPort>0){
      add(buildOrigin(room.hostAddress,room.portalPort),true);
    }
  }
  add(S.apiOrigin||location.origin,false);
  add(location.origin,false);
  return out;
}
setInterval(function(){
  if(S.joined||document.hidden)return;
  var home=$('view-home');
  if(home&&home.style.display!=='none')loadRooms(false);
},3000);

function beginJoin(r){
  if(!r.hostAddress||!r.controlPort){alert('没有拿到这个房间的地址，请手动输入 IP:端口');return}
  if(r.hasPassword){
    S.pendingJoin=r;
    $('modalTitle').textContent='加入「'+r.name+'」';
    $('modalDesc').textContent='这个房间需要密码';
    $('modalInput').value=''; modalErr.textContent=''; modal.classList.add('show');
    setTimeout(function(){$('modalInput').focus()},50);
  }else doJoin(r.hostAddress,r.controlPort,'',r);
}
function doJoin(host,port,password,room){
  var payload={host:host,port:port,password:password,nickname:S.myName,avatar:S.myAvatar,userId:S.uid};
  var candidates=preferredJoinOrigins(room);
  $('modalGo').disabled=true;
  var idx=0;
  function tryNext(){
    if(idx>=candidates.length){
      $('modalGo').disabled=false;
      modalErr.textContent='连接失败，确认在同一局域网';
      if(!modal.classList.contains('show')) alert('连接失败，确认在同一局域网');
      return;
    }
    var item=candidates[idx++];
    apiAt(item.origin,'/api/join',payload,4500).then(function(j){
      if(j.ok){
        $('modalGo').disabled=false;
        modal.classList.remove('show');
        S.directMode=!!item.direct;
        mergePeers([item.origin]);
        setRoomSession(j.sid||S.sid,item.origin);
        S.joined=true; S.room=j.room; S.self=j.self; S.pollFails=0;
        enterRoom();
        return;
      }
      var fatalErrors={wrong_password:1,room_full:1,room_closed:1,rejected:1,too_many_sessions:1};
      if(fatalErrors[j.error]||idx>=candidates.length){
        $('modalGo').disabled=false;
        var map={wrong_password:'密码错误',room_full:'房间人数已满',room_closed:'房间已关闭',rejected:'房主拒绝了加入',too_many_sessions:'浏览器会话已满'};
        var msg=map[j.error]||j.message||'加入失败';
        if(j.error==='wrong_password'){modalErr.textContent=msg;modal.classList.add('show');}
        else alert(msg);
      }else{
        tryNext();
      }
    }).catch(function(){ tryNext() });
  }
  tryNext();
}
function manualJoin(){
  var raw=$('manualAddr').value.trim();
  if(!raw)return;
  var host=raw,port=47800;
  var m=raw.match(/^\[([^\]]+)\]:(\d+)$/);
  if(m){host=m[1];port=parseInt(m[2],10)}
  else { m=raw.match(/^([^:]+):(\d+)$/); if(m){host=m[1];port=parseInt(m[2],10)} }
  doJoin(host,port,'',null);
}

// ── Artplayer 初始化（全部视频控制集成在播放器内部） ───────
function syncControlSelectorValue(ctrlName,label){
  if(!art||!art.template||!art.template.$player)return;
  var el=art.template.$player.querySelector('.art-control-'+ctrlName+' .art-selector-value');
  if(el) el.textContent=label;
  var items=art.template.$player.querySelectorAll('.art-control-'+ctrlName+' .art-selector-item');
  items.forEach(function(it){
    it.classList.toggle('art-current',it.textContent===label);
  });
}

function applyFit(mode,silent,skipSettingSync){
  if(!FIT_LABELS[mode]) mode='contain';
  S.fit=mode;
  try{localStorage.setItem(LS_FIT,mode)}catch(e){}
  if(art&&art.template&&art.template.$player){
    var p=art.template.$player;
    p.classList.toggle('lv-fit-cover',mode==='cover');
    p.classList.toggle('lv-fit-fill',mode==='fill');
  }
  syncControlSelectorValue('lv-fit',FIT_LABELS[mode]);
  if(!skipSettingSync) syncSettingsPanel();
  if(!silent&&art&&art.notice) art.notice.show='画面模式：'+FIT_LABELS[mode];
}

function setZoom(value,silent,skipSettingSync){
  var v=Math.max(100,Math.min(200,parseInt(value,10)||100));
  S.zoom=v;
  try{localStorage.setItem(LS_ZOOM,String(v))}catch(e){}
  if(video) video.style.transform=(v===100?'':'scale('+(v/100)+')');
  syncControlSelectorValue('lv-zoom',v+'%');
  if(!skipSettingSync) syncSettingsPanel();
  if(!silent&&art&&art.notice) art.notice.show='画面缩放：'+v+'%';
}

function setOverlay(show,title,text,spinning){
  if(!overlayEl)return;
  overlayEl.classList.toggle('show',!!show);
  if(art&&art.template&&art.template.$player){
    art.template.$player.classList.toggle('lv-overlay-open',!!show);
  }
  if(title!=null&&waitTitleEl) waitTitleEl.textContent=title;
  if(text!=null&&waitTextEl) waitTextEl.textContent=text;
  if(spinning!=null&&waitSpinEl) waitSpinEl.style.display=spinning?'block':'none';
}

function jumpToLiveEdge(){
  if(!video||!video.buffered||!video.buffered.length)return;
  var end=video.buffered.end(video.buffered.length-1);
  var start=video.buffered.start(0);
  var target=Math.max(start,end-0.10);
  try{
    video.playbackRate=1.0;
    video.currentTime=target;
    if(video.paused) video.play().catch(function(){});
    if(art&&art.notice) art.notice.show='已同步至实时画面';
  }catch(e){}
}

function ensureArtplayer(){
  if(art) return art;
  if(typeof window.Artplayer!=='function'){
    throw new Error('Artplayer 脚本未加载');
  }
  var container=$('artplayer');
  container.innerHTML='';

  art=new window.Artplayer({
    container:container,
    url:'',
    isLive:true,
    autoplay:false,
    muted:true,
    theme:'#E0A34D',
    lang:'zh-cn',
    pip:true,
    fullscreen:true,
    fullscreenWeb:true,
    setting:true,
    hotkey:true,
    playsInline:true,
    lock:true,
    autoOrientation:true,
    autoSize:false,
    autoMini:false,
    playbackRate:false,
    aspectRatio:false,
    flip:false,
    backdrop:true,
    layers:[
      {
        name:'lv-danmaku',
        html:'',
        mounted:function($el){
          danmakuEl=$el;
          danmakuEl.style.fontSize=S.fontSize+'px';
          applyDanmakuMode();
        }
      },
      {
        name:'lv-dm-verify',
        html:'<div class="lv-dm-verify" id="lvDmVerify">'+
             '<div class="lv-dm-verify-bar" id="lvDmVerifyBar"></div>'+
             '<div class="lv-dm-verify-line" style="top:22%">▶ 弹幕验证 1 · 浏览器端 · 匀速滚动观察是否一卡一卡</div>'+
             '<div class="lv-dm-verify-line" style="top:46%" id="lvDmVerifyLine2">▶ 弹幕验证 2 · 采样中…</div>'+
             '<div class="lv-dm-verify-line" style="top:70%">▶ 弹幕验证 3 · 边缘与文字无重影/无跳步即为流畅</div>'+
             '<div class="lv-dm-verify-hud" id="lvDmVerifyHud">弹幕验证 · 采样中…</div>'+
             '</div>',
        mounted:function($el){
          dmVerifyEl=$el.querySelector('#lvDmVerify');
          dmVerifyBarEl=$el.querySelector('#lvDmVerifyBar');
          dmVerifyHudEl=$el.querySelector('#lvDmVerifyHud');
          dmVerifyLines=[].slice.call($el.querySelectorAll('.lv-dm-verify-line'));
          if(dmVerifyOn) setDanmakuVerify(true);
        }
      },
      {
        name:'lv-overlay',
        html:'<div class="box"><div class="spinner" id="lvWaitSpin"></div><h2 id="lvWaitTitle">正在进入放映厅</h2><p id="lvWaitText">等待共享者开始共享…</p></div>',
        mounted:function($el){
          overlayEl=$el;
          waitSpinEl=$el.querySelector('#lvWaitSpin');
          waitTitleEl=$el.querySelector('#lvWaitTitle');
          waitTextEl=$el.querySelector('#lvWaitText');
          $el.addEventListener('click',function(e){
            e.stopPropagation();
            if(S.needTap) resumePlayback();
          });
        }
      },
      {
        name:'lv-topbar',
        html:'<button class="lv-top-back" id="lvBackBtn" title="返回房间列表">‹</button>'+
             '<div class="lv-top-title"><b id="lvRoomNameTop">放映厅</b><span id="lvRoomMetaTop">正在连接…</span></div>'+
             '<button class="lv-top-btn" id="lvMoreBtn" title="身份与弹幕设置">⋯</button>',
        mounted:function($el){
          roomNameTopEl=$el.querySelector('#lvRoomNameTop');
          roomMetaTopEl=$el.querySelector('#lvRoomMetaTop');
          $el.addEventListener('click',function(e){e.stopPropagation()});
          $el.querySelector('#lvBackBtn').onclick=function(e){
            e.stopPropagation();
            leaveRoom();
          };
          $el.querySelector('#lvMoreBtn').onclick=function(e){
            e.stopPropagation();
            if(art&&art.fullscreen) art.fullscreen=false;
            if(art&&art.fullscreenWeb) art.fullscreenWeb=false;
            S.inRoomSettings=true;
            $('view-room').style.display='none';
            $('view-home').style.display='none';
            $('view-settings').style.display='block';
            $('tabs').style.display='none';
          };
        }
      }
    ],
    controls:[
      {
        name:'lv-live',
        position:'left',
        index:15,
        html:'<span class="lv-live-pill sync"><span class="lv-dot"></span>实时 <span class="lv-lag"></span></span>',
        tooltip:'点击追帧回到最新画面',
        mounted:function($el){
          livePillEl=$el.querySelector('.lv-live-pill');
        },
        click:function(){
          jumpToLiveEdge();
        }
      },
      {
        name:'lv-dm-toggle',
        position:'right',
        index:10,
        html:'<span class="lv-ctrl-chip">弹幕</span>',
        tooltip:'切换画面弹幕',
        mounted:function($el){
          dmBtnEl=$el.querySelector('.lv-ctrl-chip');
          applyDanmakuMode();
        },
        click:function(){
          S.mode=(S.mode==='danmaku')?'live':'danmaku';
          try{localStorage.setItem(LS_MODE,S.mode)}catch(e){}
          applyDanmakuMode();
          renderSettings();
          if(art&&art.notice) art.notice.show=(S.mode==='danmaku')?'弹幕已开启':'弹幕已关闭';
        }
      },
      {
        name:'lv-quality',
        position:'right',
        index:12,
        html:'画质',
        selector:[
          {html:'流畅 720P30',value:'SMOOTH'},
          {html:'高清 1080P30',value:'HD'},
          {default:true,html:'超清 1080P60',value:'UHD'},
          {html:'极清 1440P60',value:'EXTREME'},
          {html:'原画',value:'ORIGINAL'}
        ],
        onSelect:function(item){
          roomApi('/api/quality',{preset:item.value}).then(function(){
            if(art&&art.notice) art.notice.show='已切换清晰度：'+item.html;
          }).catch(function(){
            if(art&&art.notice) art.notice.show='清晰度切换失败';
          });
          return item.html;
        }
      },
      {
        name:'lv-fit',
        position:'right',
        index:15,
        html:FIT_LABELS[S.fit]||'适应',
        selector:[
          {default:S.fit==='contain',html:'适应',value:'contain'},
          {default:S.fit==='cover',html:'填充',value:'cover'},
          {default:S.fit==='fill',html:'拉伸',value:'fill'}
        ],
        onSelect:function(item){
          applyFit(item.value,false);
          return item.html;
        }
      },
      {
        name:'lv-zoom',
        position:'right',
        index:18,
        html:S.zoom+'%',
        selector:ZOOM_PRESETS.map(function(z){
          return {default:S.zoom===z,html:z+'%',value:z};
        }),
        onSelect:function(item){
          setZoom(item.value,false);
          return item.html;
        }
      }
    ],
    settings:[
      {
        name:'lv-set-fit',
        html:'画面裁剪',
        tooltip:FIT_LABELS[S.fit]||'适应',
        selector:[
          {default:S.fit==='contain',html:'适应（完整显示）',label:'适应',value:'contain'},
          {default:S.fit==='cover',html:'填充（裁切黑边）',label:'填充',value:'cover'},
          {default:S.fit==='fill',html:'拉伸（铺满画面）',label:'拉伸',value:'fill'}
        ],
        onSelect:function(item){
          applyFit(item.value,false,true);
          return item.label||FIT_LABELS[item.value];
        }
      },
      {
        name:'lv-set-zoom',
        html:'画面缩放',
        tooltip:S.zoom+'%',
        range:[S.zoom,100,200,5],
        onChange:function(item){
          var val=item.range[0];
          setZoom(val,true,true);
          return val+'%';
        },
        onRange:function(item){
          var val=item.range[0];
          setZoom(val,false,true);
          return val+'%';
        }
      },
      {
        name:'lv-set-dm',
        html:'画面弹幕',
        tooltip:S.mode==='danmaku'?'开启':'关闭',
        switch:S.mode==='danmaku',
        onSwitch:function(item){
          var next=!item.switch;
          S.mode=next?'danmaku':'live';
          try{localStorage.setItem(LS_MODE,S.mode)}catch(e){}
          applyDanmakuMode(true);
          renderSettings();
          return next;
        }
      },
      {
        name:'lv-set-dm-opacity',
        html:'弹幕不透明度',
        tooltip:S.opacity+'%',
        range:[S.opacity,20,100,5],
        onChange:function(item){
          S.opacity=parseInt(item.range[0],10)||80;
          try{localStorage.setItem(LS_OPACITY,String(S.opacity))}catch(e){}
          $('opacity').value=S.opacity; $('opacityVal').textContent=S.opacity+'%';
          return S.opacity+'%';
        }
      },
      {
        name:'lv-set-dm-font',
        html:'弹幕字号',
        tooltip:S.fontSize+'px',
        range:[S.fontSize,14,36,1],
        onChange:function(item){
          S.fontSize=parseInt(item.range[0],10)||22;
          try{localStorage.setItem(LS_FONT,String(S.fontSize))}catch(e){}
          if(danmakuEl) danmakuEl.style.fontSize=S.fontSize+'px';
          $('fontSize').value=S.fontSize; $('fontSizeVal').textContent=S.fontSize+' px';
          return S.fontSize+'px';
        }
      },
      {
        name:'lv-set-dm-test',
        html:'弹幕测流畅',
        tooltip:dmVerifyOn?'开启':'关闭',
        switch:dmVerifyOn,
        onSwitch:function(item){
          var next=!item.switch;
          setDanmakuVerify(next);
          return next;
        }
      }
    ]
  });

  video=art.video;
  video.playsInline=true;
  video.addEventListener('playing',function(){
    if(!S.needTap) setOverlay(false);
  });

  applyFit(S.fit,true);
  setZoom(S.zoom,true);
  applyDanmakuMode();
  return art;
}

// ── 房间内状态与轮询 ────────────────────────────────────
function enterRoom(){
  ensureArtplayer();
  stopPlayer();
  S.inRoomSettings=false;
  S.pollFails=0;
  $('view-home').style.display='none';
  $('view-settings').style.display='none';
  $('view-room').style.display='block';
  $('tabs').style.display='none';
  S.started=false; S.lastChat=''; chatlist.innerHTML='';
  if(danmakuEl) danmakuEl.innerHTML='';
  setOverlay(true,'正在进入放映厅','等待共享者开始共享…',true);
  applyFit(S.fit,true);
  setZoom(S.zoom,true);
  applyDanmakuMode();
  poll();
  if(S.pollTimer)clearInterval(S.pollTimer);
  S.pollTimer=setInterval(poll,1500);
}
function leaveRoom(){
  if(S.pollTimer){clearInterval(S.pollTimer);S.pollTimer=null}
  if(art){
    try{if(art.fullscreen) art.fullscreen=false}catch(e){}
    try{if(art.fullscreenWeb) art.fullscreenWeb=false}catch(e){}
  }
  if(S.sid) roomApi('/api/leave',{}).catch(function(){});
  setRoomSession('','');
  S.joined=false;S.inRoomSettings=false;S.room=null;S.self=null;S.started=false;S.streamGen=0;S.directMode=false;
  setDanmakuVerify(false);
  stopPlayer();
  $('view-room').style.display='none';
  $('tabs').style.display='flex';
  showTab('home'); loadRooms(true);
}
function showTab(tab){
  $('view-home').style.display=tab==='home'?'block':'none';
  $('view-settings').style.display=tab==='settings'?'block':'none';
  $('tabs').querySelectorAll('button').forEach(function(b){
    b.classList.toggle('on',b.dataset.tab===tab);
  });
  if(tab==='home') loadRooms(true);
}
function poll(){
  roomApi('/api/session').then(function(j){
    S.pollFails=0;
    if(!j.ok||!j.joined){leaveRoom();return}
    S.room=j.room;S.self=j.self;
    var title=j.room.name||'放映厅';
    var meta=(j.room.memberCount||1)+' 人在线'+(j.sharing&&j.sharing.quality?' · '+j.sharing.quality:'')+
      (j.sharing&&j.sharing.hasAudio?' · 有声':'')+(S.directMode?' · 直连':'');
    $('roomName').textContent=title;
    $('roomMeta').textContent=meta;
    if(roomNameTopEl) roomNameTopEl.textContent=title;
    if(roomMetaTopEl) roomMetaTopEl.textContent=meta;
    var live=$('liveTag');
    if(live) live.style.display=(j.sharing&&j.sharing.active)?'':'none';
    if(art&&j.sharing&&j.sharing.quality){
      var qBtn=art.controls&&art.controls['lv-quality'];
      if(qBtn){
        var lbl=qBtn.querySelector('.art-selector-value')||qBtn;
        if(lbl&&lbl.textContent!==j.sharing.quality) lbl.textContent=j.sharing.quality;
      }
    }
    if(j.latency) S.latency=j.latency;
    if(j.room&&j.room.syncMode) applySyncMode(j.room.syncMode);
    renderChat(j.chat||[]);
    updateVideo(j);
  }).catch(function(){
    S.pollFails++;
    if(S.pollFails>=4){
      if(!S.started){
        setOverlay(true,'节点连接中断','正在检测局域网内其他节点…',true);
      }
      failoverLobby();
    }
  });
}
function updateVideo(j){
  var v=j.video||{}; var sharing=j.sharing||{};
  var gen=typeof v.gen==='number'?v.gen:0;
  if(v.status==='playing'){
    if((S.started||S.starting)&&S.streamGen!==gen) stopPlayer();
    if(!S.started&&!S.starting) startPlayer(v.mime||'', sharing.hasAudio===true, gen);
    if(S.started&&!S.needTap) setOverlay(false);
  }else{
    if(S.started||S.starting) stopPlayer();
    if(v.status==='unsupported'||v.status==='error'){
      setOverlay(true,'无法播放',v.error||'共享者暂不可观看',false);
    }else if(!sharing.active){
      setOverlay(true,'等待共享开始','共享者还没有开始共享，稍等一下…',true);
    }else{
      setOverlay(true,'正在连接画面','正在订阅共享者的媒体流…',true);
    }
  }
}

// ── 聊天 / 弹幕 ─────────────────────────────────────────
function renderChat(list){
  if(!list.length)return;
  var key=list.map(function(m){return m.id}).join('|');
  if(key===S.lastChat)return;
  var prevIds=S.lastChat?S.lastChat.split('|'):[];
  var fresh=S.lastChat?list.filter(function(m){return prevIds.indexOf(m.id)<0}):[];
  S.lastChat=key;
  chatlist.innerHTML='';
  list.slice(-30).forEach(function(m){
    var d=document.createElement('div');d.className='msg';
    d.innerHTML='<span class="who">'+esc(m.avatar||'')+' '+esc(m.nickname||'')+'</span>'+esc(m.text||'');
    chatlist.appendChild(d);
  });
  chatlist.scrollTop=chatlist.scrollHeight;
  if(S.mode==='danmaku'){fresh.forEach(fireDanmaku)}
}
function setDanmakuVerify(on){
  dmVerifyOn=!!on;
  dmVerifyStats.active=dmVerifyOn;
  if(dmVerifyEl) dmVerifyEl.classList.toggle('show',dmVerifyOn);
  if(dmVerifyRaf){cancelAnimationFrame(dmVerifyRaf);dmVerifyRaf=0}
  dmVerifyStartTs=0; dmVerifyPrevTs=0;
  dmVerifyStats.samples=[]; dmVerifyStats.janks=0; dmVerifyStats.maxMs=0;
  if(!dmVerifyOn)return;
  var reportTs=0, windowSamples=[], windowJanks=0, windowMax=0;
  function tick(ts){
    if(!dmVerifyOn)return;
    if(!dmVerifyStartTs) dmVerifyStartTs=ts;
    if(dmVerifyPrevTs>0){
      var dt=ts-dmVerifyPrevTs;
      if(dt>=2&&dt<=200){
        windowSamples.push(dt);
        if(dt>windowMax) windowMax=dt;
        if(dt>25) windowJanks++;
      }
      if(!reportTs) reportTs=ts;
      if(ts-reportTs>=500&&windowSamples.length){
        var sum=0; for(var i=0;i<windowSamples.length;i++) sum+=windowSamples[i];
        var avg=sum/windowSamples.length;
        var sorted=windowSamples.slice().sort(function(a,b){return a-b});
        var p95=sorted[Math.min(sorted.length-1,Math.floor((sorted.length-1)*0.95))];
        dmVerifyStats.hz=+(1000/avg).toFixed(1);
        dmVerifyStats.avgMs=+avg.toFixed(1);
        dmVerifyStats.p95Ms=+p95.toFixed(1);
        dmVerifyStats.maxMs=+windowMax.toFixed(1);
        dmVerifyStats.janks=windowJanks;
        var txt=dmVerifyStats.hz+'Hz · 均值 '+dmVerifyStats.avgMs+'ms · 最大 '+dmVerifyStats.maxMs+'ms · 掉帧 '+dmVerifyStats.janks;
        if(dmVerifyHudEl) dmVerifyHudEl.textContent='弹幕验证 · '+txt;
        var l2=dmVerifyLines[1];
        if(l2) l2.textContent='▶ 弹幕验证 2 · '+txt;
        windowSamples=[]; windowJanks=0; windowMax=0; reportTs=ts;
      }
    }
    dmVerifyPrevTs=ts;
    var el=dmVerifyEl;
    if(el){
      var w=el.clientWidth||window.innerWidth||1280;
      var elapsed=(ts-dmVerifyStartTs)/1000;
      var speed=Math.max(200,w/4.2);
      if(dmVerifyBarEl){
        var bx=((elapsed*speed)%(w+12))-6;
        dmVerifyBarEl.style.transform='translate3d('+bx.toFixed(2)+'px,0,0)';
      }
      var span=w+600;
      for(var k=0;k<dmVerifyLines.length;k++){
        var phase=(elapsed*speed+k*(span/3))%span;
        var x=w-phase;
        dmVerifyLines[k].style.transform='translate3d('+x.toFixed(2)+'px,0,0)';
      }
    }
    dmVerifyRaf=requestAnimationFrame(tick);
  }
  dmVerifyRaf=requestAnimationFrame(tick);
}
window.__lvDanmakuTest=function(on){
  setDanmakuVerify(on);
  return {active:dmVerifyOn};
};
function fireDanmaku(m){
  if(!danmakuEl)return;
  var d=document.createElement('div');d.className='dm';
  d.textContent=(m.avatar||'')+' '+(m.nickname||'')+': '+(m.text||'');
  d.style.top=(10+Math.random()*58)+'%';
  d.style.animationDuration=(7+Math.random()*4)+'s';
  d.style.opacity=(S.opacity/100);
  danmakuEl.appendChild(d);
  setTimeout(function(){if(d.parentNode)d.parentNode.removeChild(d)},12000);
}
function sendChat(){
  var input=$('chatInput'); var text=input.value.trim(); if(!text)return;
  input.value='';
  roomApi('/api/chat',{text:text}).catch(function(){});
}

// ── MSE 播放器：单条 SourceBuffer，音视频合流 fMP4 ───────
var ms=null,sb=null,queue=[],appending=false,reader=null,streamAbort=null,rxBuf=new Uint8Array(0);
var stats={segmentsAppended:0,segmentsDropped:0,gapsJumped:0,hardSeeks:0,quotaErrors:0};
window.__lvStats=function(){
  var ranges=[];
  var v=video;
  if(v){
    for(var i=0;i<v.buffered.length;i++){
      ranges.push([+v.buffered.start(i).toFixed(3),+v.buffered.end(i).toFixed(3)]);
    }
  }
  var q=(v&&v.getVideoPlaybackQuality)?v.getVideoPlaybackQuality():null;
  var end=(v&&v.buffered.length)?v.buffered.end(v.buffered.length-1):0;
  var lagMs=v?Math.round(Math.max(0,end-v.currentTime)*1000):0;
  var packMs=(S.latency&&typeof S.latency.fmp4PackMs==='number'&&S.latency.fmp4PackMs>=0)?S.latency.fmp4PackMs:0;
  return {
    player:'artplayer',
    artVersion:window.Artplayer&&window.Artplayer.version||'',
    fit:S.fit,
    zoom:S.zoom,
    currentTime:v?+v.currentTime.toFixed(3):0,
    readyState:v?v.readyState:0,
    playbackRate:v?v.playbackRate:1,
    lag:v?+(end-v.currentTime).toFixed(3):0,
    browserBufferMs:lagMs,
    serverLatency:S.latency,
    estimatedE2eMs:lagMs+packMs+25,
    buffered:ranges,
    queueLen:queue.length,
    segmentsAppended:stats.segmentsAppended,
    segmentsDropped:stats.segmentsDropped,
    gapsJumped:stats.gapsJumped,
    hardSeeks:stats.hardSeeks,
    quotaErrors:stats.quotaErrors,
    droppedVideoFrames:q?q.droppedVideoFrames:-1,
    totalVideoFrames:q?q.totalVideoFrames:-1,
    danmakuTest:{
      active:dmVerifyStats.active,
      hz:dmVerifyStats.hz,
      avgMs:dmVerifyStats.avgMs,
      p95Ms:dmVerifyStats.p95Ms,
      maxMs:dmVerifyStats.maxMs,
      janks:dmVerifyStats.janks
    },
    apiOrigin:S.apiOrigin,
    roomOrigin:S.roomOrigin,
    directMode:S.directMode
  };
};
function updateLiveBadge(lag){
  if(!livePillEl)return;
  var lagEl=livePillEl.querySelector('.lv-lag');
  if(!S.started||!video||!video.buffered.length){
    livePillEl.classList.remove('sync');
    if(lagEl) lagEl.textContent='';
    return;
  }
  var bufMs=Math.round(Math.max(0,lag)*1000);
  var packMs=(S.latency&&typeof S.latency.fmp4PackMs==='number'&&S.latency.fmp4PackMs>=0)?S.latency.fmp4PackMs:0;
  var totalMs=bufMs+packMs;
  var synced=(lag<0.45);
  livePillEl.classList.toggle('sync',synced);
  if(lagEl) lagEl.textContent=totalMs>=1000?(totalMs/1000).toFixed(1)+'s':(totalMs+'ms');
}
function readU32(b,o){return (((b[o]<<24)|(b[o+1]<<16)|(b[o+2]<<8)|b[o+3])>>>0)}
function boxType(b,o){return String.fromCharCode(b[o+4],b[o+5],b[o+6],b[o+7])}
function enqueueSegment(seg){
  queue.push(seg);
  while(queue.length>40){queue.shift();stats.segmentsDropped++}
}
function feedBytes(chunk){
  if(!chunk||!chunk.length)return;
  var merged;
  if(rxBuf.length===0){
    merged=chunk;
  }else{
    merged=new Uint8Array(rxBuf.length+chunk.length);
    merged.set(rxBuf,0);
    merged.set(chunk,rxBuf.length);
  }
  var off=0,len=merged.length;
  while(off+8<=len){
    var sz=readU32(merged,off);
    if(sz<8){rxBuf=new Uint8Array(0);onPlayerError(new Error('fmp4 box size '+sz));return}
    var tp=boxType(merged,off);
    if(tp==='moof'){
      if(off+sz+8>len)break;
      var sz2=readU32(merged,off+sz);
      if(sz2<8){rxBuf=new Uint8Array(0);onPlayerError(new Error('fmp4 mdat size '+sz2));return}
      var tp2=boxType(merged,off+sz);
      if(tp2==='mdat'){
        var total=sz+sz2;
        if(off+total>len)break;
        enqueueSegment(merged.slice(off,off+total));
        off+=total;
      }else{
        if(off+sz>len)break;
        enqueueSegment(merged.slice(off,off+sz));
        off+=sz;
      }
    }else{
      if(off+sz>len)break;
      enqueueSegment(merged.slice(off,off+sz));
      off+=sz;
    }
  }
  rxBuf=(off<len)?merged.slice(off):new Uint8Array(0);
}
function streamUrl(path){
  var base=S.roomOrigin||S.apiOrigin||location.origin;
  return base===location.origin?path:(base+path);
}
function streamCreds(){
  var base=S.roomOrigin||S.apiOrigin||location.origin;
  return base===location.origin?'same-origin':'omit';
}
function startPlayer(mime,hasAudio,gen){
  if(S.started||S.starting)return;
  ensureArtplayer();
  requestScreenWakeLock();
  S.starting=true; S.streamGen=gen||0;
  var myGen=S.streamGen;
  rxBuf=new Uint8Array(0);
  stats={segmentsAppended:0,segmentsDropped:0,gapsJumped:0,hardSeeks:0,quotaErrors:0};
  fetch(streamUrl('/stream/init.mp4'),{credentials:streamCreds(),headers:authHeaders()}).then(function(r){
    if(r.ok)return r.arrayBuffer();
    if(r.status===503){
      S.starting=false;
      setTimeout(function(){if(S.joined&&!S.started&&S.streamGen===myGen)startPlayer(mime,hasAudio,myGen)},600);
      return null;
    }
    throw new Error('init '+r.status);
  }).then(function(init){
    if(!init){S.starting=false;return}
    if(!S.joined||S.started||!S.starting||S.streamGen!==myGen)return;
    S.starting=false; S.started=true;
    if(!mime)mime='video/mp4; codecs="avc1.42E01F"';
    if(!('MediaSource' in window))throw new Error('浏览器不支持 MSE');
    var myMs=new MediaSource(); ms=myMs; video.src=URL.createObjectURL(myMs);
    myMs.addEventListener('sourceopen',function(){
      if(!S.started||ms!==myMs||S.streamGen!==myGen)return;
      try{
        sb=myMs.addSourceBuffer(mime);
        sb.mode='segments';
        sb.addEventListener('updateend',function(){appending=false;trimBuffer();flush()});
        sb.addEventListener('error',function(){
          console.warn('media source error',sb&&sb.error&&sb.error.message);
          onPlayerError(new Error(sb&&sb.error&&sb.error.message||'媒体解码失败'));
        });
        queue.push(new Uint8Array(init)); flush();
        fetchLive(myGen);
        video.muted=true;
        video.playbackRate=1.0;
        video.play().then(function(){
          if(hasAudio)video.muted=false;
        }).catch(function(e){
          console.warn('play blocked',e);
          showPlayHint();
        });
      }catch(e){onPlayerError(e)}
    },{once:true});
  }).catch(function(e){if(S.streamGen===myGen)onPlayerError(e)});
}
function showPlayHint(){
  S.needTap=true;
  setOverlay(true,'点击开始播放','浏览器阻止了自动播放，点一下画面即可继续。',false);
}
function resumePlayback(){
  S.needTap=false;
  setOverlay(false);
  if(!video)return;
  video.muted=false;
  video.play().catch(function(e){console.warn('play',e)});
}
function fetchLive(myGen){
  if(streamAbort)streamAbort.abort();
  streamAbort=new AbortController();
  fetch(streamUrl('/stream/live.mp4'),{credentials:streamCreds(),headers:authHeaders(),signal:streamAbort.signal}).then(function(r){
    if(!r.ok)throw new Error('live '+r.status);
    reader=r.body.getReader();
    function pump(){
      reader.read().then(function(res){
        if(S.streamGen!==myGen)return;
        if(res.done){
          onPlayerError(new Error('stream ended'));
          if(S.joined) setTimeout(poll,300);
          return;
        }
        feedBytes(res.value); flush(); pump();
      }).catch(function(e){if(e.name!=='AbortError'&&S.streamGen===myGen)onPlayerError(e)});
    }
    pump();
  }).catch(function(e){if(e.name!=='AbortError'&&S.streamGen===myGen)onPlayerError(e)});
}
function flush(){
  if(appending||!sb||!queue.length||sb.updating)return;
  var seg=queue[0];
  appending=true;
  try{
    sb.appendBuffer(seg);
    queue.shift();
    stats.segmentsAppended++;
  }catch(e){
    appending=false;
    if(e&&e.name==='QuotaExceededError'){
      stats.quotaErrors++;
      if(video&&video.buffered.length&&!sb.updating){
        var s=video.buffered.start(0),cut=Math.max(s,video.currentTime-2.0);
        if(cut>s+0.2){try{sb.remove(s,cut);return}catch(e2){}}
      }
      queue.shift();stats.segmentsDropped++;
      if(queue.length)setTimeout(flush,0);
    }else{
      queue.shift();stats.segmentsDropped++;
      if(!ms||ms.readyState!=='open'){onPlayerError(e)}
      else if(queue.length){setTimeout(flush,0)}
    }
  }
}
var lastSeekAt=0, KEEP_S=6.0, MIN_BEHIND_S=3.5, TARGET_LAG_S=0.32,
    MAX_HARD_LAG_S=1.80, FAST_CATCHUP_LAG_S=1.00, CATCHUP_LAG_S=0.55, NORMAL_LAG_S=0.30,
    CURRENT_SYNC_MODE='';
function applySyncMode(mode){
  if(!mode||mode===CURRENT_SYNC_MODE)return;
  CURRENT_SYNC_MODE=mode;
  if(mode==='REALTIME'){
    TARGET_LAG_S=0.18; NORMAL_LAG_S=0.22; CATCHUP_LAG_S=0.38; FAST_CATCHUP_LAG_S=0.70; MAX_HARD_LAG_S=1.20;
  }else if(mode==='STABLE'){
    TARGET_LAG_S=0.45; NORMAL_LAG_S=0.50; CATCHUP_LAG_S=0.80; FAST_CATCHUP_LAG_S=1.30; MAX_HARD_LAG_S=2.40;
  }else{
    TARGET_LAG_S=0.32; NORMAL_LAG_S=0.36; CATCHUP_LAG_S=0.60; FAST_CATCHUP_LAG_S=1.05; MAX_HARD_LAG_S=1.80;
  }
}
function trimBuffer(){
  if(!sb||!video||!video.buffered.length)return;
  var count=video.buffered.length;
  var start=video.buffered.start(0),end=video.buffered.end(count-1);
  var ct=video.currentTime;
  if(ct<start-0.05){
    var initTarget=Math.max(start,end-TARGET_LAG_S);
    video.currentTime=initTarget;
    ct=initTarget;
    stats.hardSeeks++;
    lastSeekAt=Date.now();
  }
  if(!video.paused&&count>1){
    for(var i=0;i<count-1;i++){
      var rEnd=video.buffered.end(i),nextStart=video.buffered.start(i+1);
      if(ct>=rEnd-0.05&&ct<nextStart){
        video.currentTime=nextStart+0.01;
        ct=video.currentTime;
        stats.gapsJumped++;
        break;
      }
    }
  }
  var cut=Math.min(end-KEEP_S,ct-MIN_BEHIND_S);
  if(cut>start+0.5&&!appending&&!sb.updating){try{sb.remove(start,cut)}catch(e){}}
  var lag=Math.max(0,end-ct);
  updateLiveBadge(lag);
  if(!video.paused){
    var now=Date.now();
    if(lag>MAX_HARD_LAG_S&&now-lastSeekAt>1500){
      lastSeekAt=now;
      video.playbackRate=1.0;
      video.currentTime=Math.max(start,end-TARGET_LAG_S);
      stats.hardSeeks++;
    }else if(lag>FAST_CATCHUP_LAG_S){
      if(video.playbackRate!==1.06)video.playbackRate=1.06;
    }else if(lag>CATCHUP_LAG_S){
      if(video.playbackRate!==1.03)video.playbackRate=1.03;
    }else if(lag<NORMAL_LAG_S){
      if(video.playbackRate!==1.0)video.playbackRate=1.0;
    }
  }
}
function onPlayerError(e){
  console.warn(e); S.needTap=false; S.starting=false;
  setOverlay(true,'画面连接中断','正在重新连接或等待共享状态更新…',false);
  S.started=false;
  updateLiveBadge(0);
}
function stopPlayer(){
  releaseScreenWakeLock();
  if(streamAbort){streamAbort.abort();streamAbort=null}
  queue=[];rxBuf=new Uint8Array(0);appending=false;sb=null;S.needTap=false;S.starting=false;
  if(video){
    try{video.pause();video.playbackRate=1.0}catch(e){}
    video.removeAttribute('src'); video.load();
  }
  if(ms){try{ms.endOfStream()}catch(e){};ms=null}
  S.started=false;
  updateLiveBadge(0);
}

var wakeLockSentinel=null;
function requestScreenWakeLock(){
  try{
    if(!navigator.wakeLock||!navigator.wakeLock.request||wakeLockSentinel)return;
    navigator.wakeLock.request('screen').then(function(sentinel){
      wakeLockSentinel=sentinel;
      sentinel.addEventListener('release',function(){if(wakeLockSentinel===sentinel)wakeLockSentinel=null});
    }).catch(function(){});
  }catch(e){}
}
function releaseScreenWakeLock(){
  try{
    if(wakeLockSentinel){wakeLockSentinel.release().catch(function(){});wakeLockSentinel=null}
  }catch(e){}
}
document.addEventListener('visibilitychange',function(){
  if(document.visibilityState==='visible'&&S.started) requestScreenWakeLock();
});

// ── 事件绑定 ────────────────────────────────────────────
$('identityBtn').onclick=function(){
  S.inRoomSettings=false; showTab('settings');
  $('view-home').style.display='none'; $('view-settings').style.display='block';
};
$('settingsBack').onclick=function(){
  if(S.joined&&S.inRoomSettings){
    S.inRoomSettings=false;
    $('view-settings').style.display='none';
    $('view-room').style.display='block';
    $('tabs').style.display='none';
  }else{
    S.inRoomSettings=false;
    showTab('home');
  }
};
$('saveProfile').onclick=saveIdentity;
$('refreshBtn').onclick=function(){loadRooms(true)};
$('manualBtn').onclick=manualJoin;
$('manualAddr').addEventListener('keydown',function(e){if(e.key==='Enter')manualJoin()});
$('modeSeg').querySelectorAll('button').forEach(function(b){
  b.onclick=function(){
    S.mode=b.dataset.mode;
    try{localStorage.setItem(LS_MODE,S.mode)}catch(e){}
    applyDanmakuMode(); renderSettings();
  };
});
$('opacity').oninput=function(){
  S.opacity=parseInt(this.value,10);
  $('opacityVal').textContent=S.opacity+'%';
  try{localStorage.setItem(LS_OPACITY,String(S.opacity))}catch(e){}
};
$('fontSize').oninput=function(){
  S.fontSize=parseInt(this.value,10);
  $('fontSizeVal').textContent=S.fontSize+' px';
  if(danmakuEl) danmakuEl.style.fontSize=S.fontSize+'px';
  try{localStorage.setItem(LS_FONT,String(S.fontSize))}catch(e){}
};
$('tabs').querySelectorAll('button').forEach(function(b){
  b.onclick=function(){showTab(b.dataset.tab)};
});
$('sendBtn').onclick=sendChat;
$('chatInput').addEventListener('keydown',function(e){if(e.key==='Enter')sendChat()});
$('modalGo').onclick=function(){
  if(!S.pendingJoin)return;
  var pw=$('modalInput').value; doJoin(S.pendingJoin.hostAddress,S.pendingJoin.controlPort,pw,S.pendingJoin);
};
$('modalInput').addEventListener('keydown',function(e){if(e.key==='Enter')$('modalGo').click()});
modal.addEventListener('click',function(e){if(e.target===modal)modal.classList.remove('show')});

// 页面关闭时尽量通知服务端释放会话与媒体订阅
window.addEventListener('pagehide',function(){
  if(!S.joined||!S.sid)return;
  var base=S.roomOrigin||S.apiOrigin||location.origin;
  var url=(base===location.origin?'':base)+'/api/leave?sid='+encodeURIComponent(S.sid);
  try{
    if(base===location.origin&&navigator.sendBeacon){
      navigator.sendBeacon(url,'{}');
    }else{
      fetch(url,{method:'POST',keepalive:true,headers:authHeaders({'Content-Type':'application/json'}),body:'{}'}).catch(function(){});
    }
  }catch(e){}
});

loadIdentity();
loadRooms(true);
if(S.sid){
  roomApi('/api/session').then(function(j){
    if(j&&j.ok&&j.joined){S.joined=true;S.room=j.room;S.self=j.self;enterRoom()}
    else{setRoomSession('','')}
  }).catch(function(){});
}
})();
