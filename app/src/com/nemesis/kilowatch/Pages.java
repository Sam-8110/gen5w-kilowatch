package com.nemesis.kilowatch;

/** The remote pages: a PIN form and the status page (which reads /api/status every 5 s). */
final class Pages {
    private Pages() {}

    private static final String HEAD = "<!doctype html><html><head><meta charset=utf-8>"
        + "<meta name=viewport content='width=device-width,initial-scale=1'><title>Kilowatch</title><style>"
        + "body{margin:0;background:#080D12;color:#E8EDF2;font:16px -apple-system,system-ui,Segoe UI,Roboto,sans-serif}"
        + ".w{max-width:440px;margin:0 auto;padding:28px 20px}"
        + ".b{display:flex;align-items:center;gap:10px;color:#3DC4E6;font-weight:600;letter-spacing:.08em;font-size:13px}"
        + ".c{background:linear-gradient(160deg,#1C2A37,#0F171F);border:1px solid #22303D;border-radius:18px;padding:20px;margin-top:16px}"
        + ".l{color:#A9B4C0;font-size:12px;letter-spacing:.08em;text-transform:uppercase}"
        + ".r{display:flex;justify-content:space-between;padding:10px 0;border-top:1px solid #1E2A36}.r:first-child{border:0}.r>span:first-child{white-space:nowrap;margin-right:12px}.r>span+span{text-align:right}"
        + ".r>span:first-child{color:#A9B4C0}"
        + "input{width:100%;box-sizing:border-box;font-size:28px;letter-spacing:.3em;text-align:center;background:#0A1016;color:#E8EDF2;border:1px solid #2A3A48;border-radius:12px;padding:14px}"
        + "button{margin-top:14px;width:100%;font-size:18px;padding:14px;border:0;border-radius:26px;background:#3DC4E6;color:#06161C;font-weight:600}"
        + "</style></head><body><div class=w><div class=b>&#9889; KILOWATCH</div>";

    static String pin(String msg) {
        return HEAD + "<div class=c><div class=l>PIN 번호 입력</div><p style='color:#A9B4C0;margin:8px 0 16px'>차량 화면의 KiloWatch &rsaquo; 원격 상태에서 PIN을 확인하세요.</p>"
            + "<form action=/login method=get><input name=pin inputmode=numeric autocomplete=off maxlength=6 autofocus>"
            + (msg == null ? "" : "<p style='color:#E8A33A'>" + msg + "</p>")
            + "<button>열림</button></form></div></div></body></html>";
    }

    static String status() {
        return HEAD
            + "<div class=c style='display:flex;align-items:center;gap:20px'>"
            + "<svg width=120 height=120 viewBox='0 0 120 120'><circle cx=60 cy=60 r=50 fill=none stroke='#1E2C38' stroke-width=10 />"
            + "<circle id=ring cx=60 cy=60 r=50 fill=none stroke='#3DC4E6' stroke-width=10 stroke-linecap=round stroke-dasharray='0 400' transform='rotate(-90 60 60)'/>"
            + "<text id=soc x=60 y=68 text-anchor=middle fill='#E8EDF2' font-size=28>—</text></svg>"
            + "<div><div id=t style='font-size:30px;font-weight:300'>…</div><div id=s style='color:#A9B4C0;margin-top:4px'></div></div></div>"
            + "<div class=c><div id=rows></div></div>"
            + "<div id=ctl class=c style='display:none'></div>"
            + "<p id=u style='color:#8D99A6;font-size:13px;margin-top:14px'></p>"
            + "<p id=f style='color:#8D99A6;font-size:13px'></p></div>"
            + "<script>"
            + "var T={ac:'충전 중',dc:'급속 충전 중',waiting:'연결됨 · 대기 중',done:'충전 완료',stopped:'충전 중 stopped',"
            + "v2l:'V2L 사용 중',idle:'주차됨',unplugged:'충전 케이블 미연결',unknown:'차량 정보 기다리는 중'};"
            + "function f(v,d){return v==null?'—':(+v).toFixed(d)}"
            + "function dur(m){if(m==null)return'—';return m<60?m+' min':Math.floor(m/60)+' hr '+('0'+m%60).slice(-2)+' min'}"
            + "function row(a,b){return '<div class=r><span>'+a+'</span><span>'+b+'</span></div>'}"
            + "function go(){fetch('/api/status',{cache:'no-store'}).then(function(r){if(r.status==401){location.reload();throw 0}return r.json()}).then(function(j){"
            + "var warm=j.conditioning&&!j.charging;"
            + "var c=warm||j.state=='dc'||j.state=='stopped'||j.state=='v2l'?'#E8A33A':j.state=='unplugged'?'#8D99A6':'#3DC4E6';"
            + "document.getElementById('ring').setAttribute('stroke',c);"
            + "document.getElementById('ring').setAttribute('stroke-dasharray',(j.battery==null?0:j.battery*3.1416)+' 400');"
            + "document.getElementById('soc').textContent=j.battery==null?'—':Math.floor(j.battery+.01)+'%';"
            + "document.getElementById('t').textContent=warm?'배터리 예열 중':(T[j.state]||j.state);"
            + "var lim=j.state=='dc'?j.limit_dc:j.limit_ac;"
            + "document.getElementById('s').textContent=(j.charging?f(j.power_kw,1)+' kW · ':'')+(lim?'limit '+lim+'%':'');"
            + "var h='';if(j.charging){h+=row('충전 전력',f(j.power_kw,1)+(j.power_estimated?' kW (estimated)':' kW'))+row('목표 충전량까지 남은 시간',dur(j.minutes_left));"
            + "if(j.minutes_left!=null)h+=row('충전 완료 예정',new Date(j.time+j.minutes_left*60000).toLocaleTimeString([],{hour:'numeric',minute:'2-digit'}))}"
            + "if(j.session_kwh!=null)h+=row('이번 충전량',f(j.session_kwh,1)+' kWh');"
            + "h+=row('주행 가능 거리',f(j.range,0)+' km')+row('완속 충전 한도',j.limit_ac==null?'—':j.limit_ac+'%')+row('급속 충전 한도',j.limit_dc==null?'—':j.limit_dc+'%');"
            + "if(j.battery_temp_c!=null)h+=row('배터리 온도',(j.temp_unit?j.temp_unit=='F':false)?Math.round(j.battery_temp_c*1.8+32)+'°F':j.battery_temp_c+'°C');"
            + "if(j.conditioning!=null)h+=row('배터리 컨디셔닝',j.conditioning?'작동 중':'작동 안 함');"
            + "var P={starting:'차량에 배터리 예열 요청',on:'배터리 예열 중',stopping:'취소 중'};"
            + "if(P[j.precondition])h+=row('배터리 예열',P[j.precondition]);"
            + "if(j.full_charge=='once'||j.full_charge=='monthly')h+=row(j.full_charge=='once'?'이번만 100% 충전':'매월 완충','100%까지'+(j.full_charge_back?', then back to '+j.full_charge_back:''));"
            + "if(j.place)h+=row('충전 장소',j.place);"
            + "if(j.month_kwh!=null)h+=row('이번 달',f(j.month_kwh,1)+' kWh · ₩'+f(j.month_cost,0)+(j.month_free_kwh>=0.05?' · '+f(j.month_free_kwh,1)+' kWh free':''));"
            + "if(j.last_session_kwh!=null)h+=row('최근 충전',f(j.last_session_kwh,1)+' kWh, '+new Date(j.last_session_end).toLocaleString([],{month:'short',day:'numeric',hour:'numeric',minute:'2-digit'}));"
            + "function t(x){return new Date(x).toLocaleString([],{month:'short',day:'numeric',hour:'numeric',minute:'2-digit'})}"
            + "function x(v){var d=document.createElement('i');d.textContent=v;return d.innerHTML}"
            + "if(j.smart_charging=='planned')h+=row('스마트 충전',(j.smart_ready?'충전 완료 예정 '+new Date(j.smart_ready).toLocaleTimeString([],{hour:'numeric',minute:'2-digit'}):'예약됨')+(j.smart_limit?' · to '+j.smart_limit+'%':''));"
            + "if(j.next_trip_battery!=null)h+=row(x(j.next_trip_to)+' 왕복','about '+j.next_trip_battery+'%');"
            + "if(j.last_drive_end){var v=j.last_drive_vs_usual,w=j.last_drive_from&&j.last_drive_to?j.last_drive_from+' \u2192 '+j.last_drive_to:'',g=v==null||Math.abs(v)<8?'':' · <span style=\"color:'+(v>0?'#F5B550':'#5FD69C')+'\">'+f(Math.abs(v),0)+'% '+(v>0?'더':'덜')+' than usual</span>';"
            + "h+=row('최근 주행',(w?x(w)+'<br>':'')+f(j.last_drive_distance,1)+' km'+' · '+f(j.last_drive_kwh,1)+' kWh'+g+(j.last_drive_recovered_kwh?'<br>'+f(j.last_drive_recovered_kwh,1)+' kWh recovered':'')+'<br>'+t(j.last_drive_end))}"
            + "if(j.month_drive_distance)h+=row('이번 달 주행',f(j.month_drive_distance,0)+' km'+' · '+f(j.month_drive_kwh,1)+' kWh');"
            + "if(j.battery_health!=null)h+=row('배터리 상태',j.battery_health+'%');"
            + "if(j.charge_port=='open')h+=row('충전구','열림');"
            + "document.getElementById('rows').innerHTML=h;"
            + "var c2=document.getElementById('ctl'),ft=document.getElementById('f');"
            + "if(!j.control){c2.style.display='none';ft.textContent='상태만 표시합니다. 차량 설정에서 원격 충전 중지가 꺼져 있습니다.'}"
            + "else{c2.style.display='block';ft.textContent='Your charge limits stay as they are, un덜 the car only stops with a lower one (always so on DC). Resume starts it again.';"
            + "if(!busy){if(j.busy)c2.innerHTML='<p>'+j.busy+'\u2026</p>';else if(j.stopped)c2.innerHTML='<div class=l>여기에서 충전을 중지했습니다</div><button onclick=\"act(\\'resume\\')\">충전 재개</button>'+msg();"
            + "else if(j.can_stop)c2.innerHTML='<button style=\"background:#E8A33A\" onclick=\"act(\\'stop\\')\">충전 중지</button>'+msg();"
            + "else c2.innerHTML='<div class=l>충전 중지</div><p style=\"color:#8D99A6;margin:8px 0 0\">현재 중지할 수 없습니다: '+(j.stop_note||'')+'.</p>'+msg()}}"
            + "document.getElementById('u').textContent='업데이트: '+new Date(j.time).toLocaleTimeString();"
            + "}).catch(function(e){if(e!==0)document.getElementById('u').textContent='차량 전원이 꺼져 있거나 연결할 수 없습니다. 다시 시도합니다…'})}"
            + "var busy=false,last='';function msg(){return last?'<p style=\"color:#C3CCD5;margin:12px 0 0\">'+last+'</p>':''}"
            + "function act(w){if(w=='stop'&&!confirm('충전 중지?'))return;"
            + "busy=true;document.getElementById('ctl').innerHTML='<p>Sending to the car\u2026</p>';"
            + "fetch('/api/'+w,{method:'POST',headers:{'X-Kilowatch':'1'},credentials:'same-origin'}).then(function(r){return r.json()})"
            + ".then(function(r){last=r.message}).catch(function(){last='The car didn\\'t answer.'}).then(function(){busy=false;go()})}"
            + "go();setInterval(go,5000);</script></body></html>";
    }
}
