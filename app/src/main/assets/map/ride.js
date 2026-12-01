(function () {
    "use strict";
    var query = new URLSearchParams(location.search), mode = query.get("mode"), live = mode === "live", preview = mode === "preview", replay = mode === "replay";
    document.body.className = mode + (query.get("theme") === "dark" ? " dark" : "");
    // Draw a symmetric layers mark instead of skewing a bordered box: old WebViews
    // clip the box-shadow at fractional densities and make that icon look broken.
    function drawLayerIcon() {
        var canvas = document.getElementById("layerIcon"), scale = Math.min(3, Math.max(1, window.devicePixelRatio || 1));
        canvas.width = Math.round(24 * scale); canvas.height = Math.round(24 * scale);
        var ctx = canvas.getContext("2d");
        if (!ctx) return;
        ctx.scale(canvas.width / 24, canvas.height / 24);
        ctx.strokeStyle = getComputedStyle(canvas).color;
        ctx.lineWidth = 1.7; ctx.lineJoin = "round"; ctx.lineCap = "round";
        ctx.beginPath(); ctx.moveTo(12,3.5); ctx.lineTo(21,8); ctx.lineTo(12,12.5); ctx.lineTo(3,8); ctx.closePath(); ctx.stroke();
        [12.5,17].forEach(function(y) {
            ctx.beginPath(); ctx.moveTo(3,y); ctx.lineTo(12,y+4.5); ctx.lineTo(21,y); ctx.stroke();
        });
    }
    drawLayerIcon();
    var reducedMotion=window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    var map = L.map("map", {preferCanvas:true, zoomControl:false, minZoom:0, maxZoom:21, zoomSnap:.25,
        fadeAnimation:!reducedMotion,zoomAnimation:!reducedMotion,markerZoomAnimation:!reducedMotion,
        dragging:!preview, touchZoom:!preview, doubleClickZoom:!preview, scrollWheelZoom:false, keyboard:!preview});
    map.setView([30,110],4,{animate:false});
    map.attributionControl.setPrefix(false);
    if (!preview) L.control.zoom({position:"bottomright",zoomInTitle:"放大",zoomOutTitle:"缩小"}).addTo(map);
    L.control.scale({imperial:false, maxWidth:65}).addTo(map);
    var id = function (key) { return document.getElementById(key); };
    var selector = id("roads"), source = id("source"), bounds = L.latLngBounds([]), first, last, startPin, endPin;
    var preference=query.get("source") || "vector";
    var layers = {}, packs = [], selected = "", slow, failure = "", follow = live, initialized = false;
    var packsReady=false, packReadError=false, packRequest=0, catalogKey="", layerRevision=0, browsing=null, messageKey="", action="", unsupported=false, sparsePack=false;
    var osm = "© OpenStreetMap contributors", credit = "", active, routeError = "", routeRetry=null, coverage = "";
    var obscuredFraction=window.RoadViewport.fraction(query.get("obscured")), viewport, viewportKey="";
    var pendingInitialFit=!live, userMoved=false, pendingFocus=null;
    function updateViewport() {
        var size=map.getSize();
        viewport=window.RoadViewport.layout(size.x,size.y,obscuredFraction,preview);
        var key=[size.x,size.y,viewport.covered].join(":");
        if(key===viewportKey)return;
        viewportKey=key;
        document.body.style.setProperty("--map-obscured-bottom",viewport.covered+"px");
        document.body.style.setProperty("--map-visible-height",viewport.visible+"px");
        document.body.classList.toggle("sheet-map",obscuredFraction>0);
        document.body.classList.toggle("sheet-compact",viewport.compact);
        document.body.classList.toggle("sheet-hidden",viewport.hidden);
    }
    // The Leaflet camera owns the viewport. MapLibre is only a basemap here;
    // applying GL padding would misalign it with the recorded route overlay.
    function centerVisible(point,zoom) {
        updateViewport();
        if(viewport.hidden || !hostActive)return;
        var projected=map.project(point,zoom);
        projected.y+=viewport.covered/2;
        map.setView(map.unproject(projected,zoom),zoom,{animate:false});
    }
    function initialFit() {
        if(!window.RoadViewport.shouldInitialFit(pendingInitialFit,userMoved,hostActive,viewport))return;
        if(fit() && pendingFocus) {centerVisible(pendingFocus,16);pendingFocus=null;}
    }
    window.setBottomObscured=function(value) {
        var next=window.RoadViewport.fraction(value);
        if(next===obscuredFraction)return;
        obscuredFraction=next;updateViewport();
        // Only a previously hidden, never manipulated initial view may fit now.
        // Settling or dragging a sheet does not refit an already displayed map.
        initialFit();
    };
    updateViewport();
    function showMessage() {
        var text = routeRetry ? routeError : coverage || failure || routeError;
        action="";
        if(!preview){
            if(routeRetry)action="route";
            else if(coverage)action="coverage";
            else if(failure){
                if(selected==="offline" && packReadError)action="packs";
                else action=unsupported || sparsePack?"layers":"retry";
            }
        }
        if(mode==="area" && action==="layers")action="";
        var key=text+"|"+action;
        if(key===messageKey)return;
        messageKey=key;
        id("status").textContent = text;
        id("message").hidden = !text;
        document.body.classList.toggle("map-error",!!text);
        id("retry").hidden = !action;
        id("retry").textContent=action==="coverage" ? "查看范围" : action==="layers" ? "选择图层" : "重试";
    }
    function escapeHtml(text) { var span = document.createElement("span"); span.textContent = text || ""; return span.innerHTML; }
    function register(key, url, options, title, attribution) {
        var layer = L.tileLayer(url, Object.assign({updateWhenIdle:true, keepBuffer:0, maxZoom:21,
            attribution:'<a href="#credits" class="credit">' + escapeHtml(attribution) + '</a>'}, options));
        layers[key] = {layer:layer,title:title,credit:attribution};
        var failed = false, loaded=false, offline=key.indexOf("pack-")===0;
        layer.on("loading", function () {
            if (active !== layer) return;
            failed = false;loaded=false;sparsePack=false;failure = ""; showMessage(); clearTimeout(slow);
            slow = setTimeout(function () {
                if (active === layer) { failure = "底图加载较慢"; showMessage(); }
            }, 7500);
        });
        layer.on("tileerror", function () { failed = true; });
        layer.on("tileload", function () { loaded = true; });
        layer.on("load", function () {
            if (active !== layer) return;
            clearTimeout(slow);
            sparsePack=offline && failed && !loaded;
            failure = sparsePack ? "这里缺少离线地图，可移动或缩放查看其他区域" : failed && !offline ? "在线底图未能载入" : "";
            showMessage();
        });
    }
    register("cycle","https://a.tile-cyclosm.openstreetmap.fr/cyclosm/{z}/{x}/{y}.png",
        {maxNativeZoom:18,className:"cycle-tiles"},"骑行地图","CyclOSM · " + osm);
    register("street","https://tile.openstreetmap.org/{z}/{x}/{y}.png",{maxNativeZoom:19,className:"street-tiles"},"基础地图",osm);
    if(window.maplibregl && L.maplibreGL) {
        var vector=L.maplibreGL({style:query.get("theme")==="dark" ? "online-dark.json" : "online-positron.json",
            attributionControl:false,interactive:false,padding:0,renderWorldCopies:true});
        var removeVector=vector.onRemove;
        vector.onRemove=function(map) {
            if(this.getMaplibreMap())removeVector.call(this,map);
            else if(this._container && this._container.parentNode)this._container.parentNode.removeChild(this._container);
        };
        vector.getAttribution=function(){return '<a href="#credits" class="credit">OpenFreeMap · © OpenMapTiles · © OpenStreetMap contributors</a>';};
        layers.vector={layer:vector,title:"标准地图",credit:"OpenFreeMap · OpenMapTiles · © OpenStreetMap contributors · ODbL 1.0 · openfreemap.org · openstreetmap.org/copyright。Positron / Dark 样式源自 CartoDB Basemaps（Stamen、Paul Norman），CC BY 3.0；OpenMapTiles 样式设计 CC BY 4.0。本应用调整了配色与中文标注。"};
    }
    document.addEventListener("click", function (e) {
        if (e.target.closest && e.target.closest(".credit")) {
            e.preventDefault();
            var details = credit;
            if (selected === "cycle") details += " · 瓦片托管：OpenStreetMap France";
            if (selected === "cycle" || selected === "street") details += " · 数据许可 ODbL 1.0";
            if (selected === "pack-f8583ab82fe9b888bb92fb991a3d9d3f02b96dc175e5386418f1d4eb8d0a8c43")
                details += " · 西湖地图由踏风团队制图，图像许可 CC BY 4.0，源数据许可 ODbL 1.0。";
            id("creditText").textContent = details;
            id("osmCredit").hidden = !/OpenStreetMap/i.test(credit);
            id("vectorCredit").hidden = !/OpenFreeMap/i.test(credit);
            var dialog = id("credits"); if (dialog.showModal) dialog.showModal(); else dialog.setAttribute("open","");
        }
    });
    id("dismiss").onclick = function () { var d=id("credits"); if(d.close) d.close(); else d.removeAttribute("open"); };
    function requestJson(path, next, fail) {
        var xhr = new XMLHttpRequest(); xhr.open("GET",path); xhr.timeout = 20000;
        xhr.onload = function () {
            if (xhr.status !== 200) { fail(); return; }
            var data; try { data = JSON.parse(xhr.responseText); } catch (_) { fail(); return; }
            next(data);
        };
        xhr.onerror = xhr.ontimeout = fail; xhr.send();
    }
    function loadPacks(next) {
        var request=++packRequest;
        requestJson("packs.json", function (data) {
            if(request!==packRequest)return;
            var changed=packReadError || catalogKey!==JSON.stringify(data);
            packReadError=false;
            if(!changed){next(false);return;}
            catalogKey=JSON.stringify(data);
            Array.from(selector.options).forEach(function(option){if(option.value.indexOf("pack-")===0)selector.removeChild(option);});
            packs = data;
            data.forEach(function (p) {
                var key="pack-" + p.id, option = document.createElement("option");
                var options={minZoom:Math.max(0,p.min-2),minNativeZoom:p.min, maxNativeZoom:p.max};
                if(p.bounds[0]<=p.bounds[2]) options.bounds=[[p.bounds[1],p.bounds[0]],[p.bounds[3],p.bounds[2]]];
                var themeQuery = p.mapsforge && query.get("theme") === "dark" ? "?theme=dark" : "";
                if(!layers[key])register(key,"tiles/"+p.id+"/{z}/{x}/{y}"+themeQuery,options,p.name,p.credit || ("离线地图 · "+p.name));
                option.value=key; option.textContent=p.name; selector.appendChild(option);
            });
            next(true);
        }, function(){if(request===packRequest){var changed=!packReadError;packReadError=true;next(changed);}});
    }
    function contains(p, lat, lon) {
        var b=p.bounds, lng=((lon+180)%360+360)%360-180;
        return lat>=b[1] && lat<=b[3] && (b[0]<=b[2] ? lng>=b[0] && lng<=b[2] : lng>=b[0] || lng<=b[2]);
    }
    function packForKey(key) {return packs.find(function(item){return "pack-"+item.id===key;});}
    function packBounds(p,near) {
        var b=p.bounds, east=b[2]<b[0]?b[2]+360:b[2];
        var shift=360*Math.round((near-(b[0]+east)/2)/360);
        return L.latLngBounds([b[1],b[0]+shift],[b[3],east+shift]);
    }
    function autoPack() {
        var center=map.getCenter(), point=live && follow && last ? last : [center.lat,center.lng];
        var current=packForKey(selected);
        if(current && contains(current,point[0],point[1]))return current;
        return packs.find(function(p){return contains(p,point[0],point[1]);}) || current || packs[0];
    }
    function checkCoverage() {
        coverage="";
        var p=packForKey(selected);
        if(p) {
            var view=map.getBounds(), extent=packBounds(p,view.getCenter().lng);
            if(!view.intersects(extent))coverage=selector.value==="offline"?"这里暂无离线地图":"已超出这个地区的覆盖范围";
            else if(map.getZoom()<Math.max(0,p.min-2))coverage="放大后可查看此离线地图";
        }
        showMessage();
    }
    map.on("moveend",function(){
        if(packsReady && selector.value==="offline")setLayer(false);
        checkCoverage();
    });
    function setLayer(force) {
        var key=selector.value;
        if(key==="offline"){var p=autoPack();key=p?"pack-"+p.id:"offline";}
        if(key===selected && !force)return;
        var revision=++layerRevision;
        clearTimeout(slow);
        unsupported=false;sparsePack=false;
        if(active)map.removeLayer(active);
        active=null;selected=key;coverage="";
        document.body.classList.toggle("vector-map",key==="vector");
        var entry=layers[key];
        if(!entry) {
            source.textContent=key==="vector" ? "标准地图" : "离线 · 未安装";
            unsupported=true;credit="";
            failure=key==="vector" ? "此设备无法显示标准地图" : packReadError?"离线地区列表未能载入":"手机中还没有离线地区";
            showMessage();return;
        }
        active=entry.layer;credit=entry.credit;map.setMinZoom(0);
        source.textContent=entry.title;failure="";showMessage();
        try { active.addTo(map);checkCoverage(); }
        catch(e) {unsupported=true;failure=key==="vector"?"此设备无法显示标准地图":"此图层暂不可用";showMessage();return;}
        if(key==="vector") {
            var gl=active.getMaplibreMap();
            var vectorFailed=false;
            slow=setTimeout(function(){if(revision===layerRevision){failure="在线地图加载较慢";showMessage();}},10000);
            gl.on("error",function(){if(revision===layerRevision){vectorFailed=true;clearTimeout(slow);failure="在线地图暂时不可用";showMessage();}});
            gl.on("sourcedata",function(e){if(e.sourceDataType==="content" && e.tile && e.tile.state==="loaded")vectorFailed=false;});
            gl.on("idle",function(){if(revision===layerRevision && !vectorFailed && gl.areTilesLoaded()){clearTimeout(slow);failure="";showMessage();}});
        }
    }
    function chooseSource(key) {
        if(key===preference)return;
        preference=key;selector.value=key;setLayer(false);
        if(mode!=="area")location.href="https://appassets.androidplatform.net/map/select-source?source="+encodeURIComponent(key);
    }
    function applyPreference() {
        var key=preference;
        if(key.indexOf("pack-")===0 && !packForKey(key))key="offline";
        selector.value=key;
        if(!selector.value)selector.value="vector";
    }
    window.setPreferredMapSource=function(key) {
        if(mode==="area" || typeof key!=="string" || key===preference)return;
        preference=key;
        if(!packsReady)return;
        if(key==="offline" || (key.indexOf("pack-")===0 && !packForKey(key))) {
            loadPacks(function(){applyPreference();setLayer(false);});
        } else {applyPreference();setLayer(false);}
    };
    selector.onchange=function(){chooseSource(selector.value);};
    function closeLayers() {
        if(id("layerSheet").hidden)return;
        id("layerSheet").hidden=true; id("layers").setAttribute("aria-expanded","false"); id("layers").focus();
    }
    function renderLayers() {
        var list=id("layerList"); list.textContent="";
        function group(title,kind) {
            var section=document.createElement("section"), heading=document.createElement("h2");
            section.className=kind+"-group";heading.textContent=title;section.appendChild(heading);list.appendChild(section);
            return section;
        }
        var online=group("在线地图","online"), offline=group("离线地图","offline");
        var hints={vector:"道路与中文地名",cycle:"骑行线路与地形",street:"街道与建筑",offline:"使用覆盖当前位置的离线地图"};
        Array.from(selector.options).forEach(function(option) {
            var key=option.value, pack=packForKey(key), chosen=selector.value===key;
            if(key==="offline" && !packs.length && !chosen)return;
            var button=document.createElement("button");
            button.className="layer-row"+(chosen?" chosen":"");
            button.setAttribute("aria-pressed",String(chosen));
            var hint=hints[key] || "";
            if(key==="offline" && chosen && active && !coverage && packForKey(selected))hint="当前地区 · "+packForKey(selected).name;
            var swatch=pack?"pack":key;
            button.innerHTML='<span class="swatch '+swatch+'" aria-hidden="true"></span><span class="details">'+escapeHtml(option.textContent)+(hint?'<small>'+escapeHtml(hint)+'</small>':'')+'</span><span class="check" aria-hidden="true">'+(chosen?'✓':'')+'</span>';
            button.onclick=function(){chooseSource(key);closeLayers();};(pack || key==="offline"?offline:online).appendChild(button);
        });
        if(!packs.length){var empty=document.createElement("p");empty.textContent=packReadError?"离线地区列表未能载入。":"暂无离线地区，可在设置的离线地图中导入。";offline.appendChild(empty);}
    }
    function openLayers() {
        renderLayers();id("layerSheet").hidden=false;id("layers").setAttribute("aria-expanded","true");id("closeLayers").focus();
        // Imports and deletions can happen in the native settings while this WebView survives.
        if(packsReady)loadPacks(function(changed){
            if(!changed)return;
            applyPreference();setLayer(selected==="offline");
            if(!id("layerSheet").hidden)renderLayers();
        });
    }
    id("layers").onclick=openLayers;
    id("closeLayers").onclick=closeLayers;
    id("layerSheet").onclick=function(e){if(e.target===this)closeLayers();};
    document.addEventListener("keydown",function(e){
        if(id("layerSheet").hidden)return;
        if(e.key==="Escape"){e.preventDefault();closeLayers();}
        if(e.key==="Tab"){
            var buttons=id("layerSheet").querySelectorAll("button"), edge=e.shiftKey?buttons[0]:buttons[buttons.length-1];
            if(document.activeElement===edge){e.preventDefault();(e.shiftKey?buttons[buttons.length-1]:buttons[0]).focus();}
        }
    });
    id("retry").onclick=function(){
        if(action==="route" && routeRetry){
            var retry=routeRetry;routeRetry=null;routeError="正在读取路线";showMessage();retry();return;
        }
        if(action==="layers"){openLayers();return;}
        if(action==="packs"){loadPacks(function(){applyPreference();setLayer(true);});return;}
        var p=packForKey(selected);
        if(action==="coverage" && p){
            userMoved=true;followState(false);pendingInitialFit=false;updateViewport();
            var extent=packBounds(p,map.getCenter().lng);
            var zoom=Math.max(Math.max(0,p.min-2),Math.min(p.max,map.getBoundsZoom(extent,false,
                L.point(viewport.topLeft).add(viewport.bottomRight))));
            centerVisible(extent.getCenter(),zoom);
        } else setLayer(true);
    };
    function fit() {
        map.invalidateSize({animate:false,pan:false});
        updateViewport();
        var extent=L.latLngBounds([]);
        if(bounds.isValid())extent.extend(bounds);
        if(courseBounds && courseBounds.isValid())extent.extend(courseBounds);
        if(!extent.isValid() || viewport.hidden || !hostActive)return false;
        map.fitBounds(extent,{paddingTopLeft:viewport.topLeft,paddingBottomRight:viewport.bottomRight,maxZoom:17,animate:false});
        pendingInitialFit=false;
        return true;
    }
    function followState(value) {
        follow=value; id("follow").classList.toggle("active",value); id("follow").setAttribute("aria-pressed",String(value));
    }
    var pendingRideCenter=false;
    function centerRider(zoom){
        if(!last)return;
        pendingRideCenter=!hostActive || viewport.hidden;
        if(!pendingRideCenter)centerVisible(last,zoom);
    }
    window.setMapBrowsing=function(enabled) {
        var wasBrowsing=browsing;browsing=!!enabled;
        document.body.classList.toggle("instrument-map",!browsing);
        if(live && wasBrowsing===true && !browsing){
            closeLayers();followState(true);
            centerRider(Math.max(15,map.getZoom()));
        }
    };
    id("fit").onclick=function(){
        if(!bounds.isValid() && !(courseBounds && courseBounds.isValid()))return;
        userMoved=true;followState(false);fit();
    };
    if(mode==="area"){id("fit").title="查看覆盖范围";id("fit").setAttribute("aria-label","查看覆盖范围");}
    id("follow").hidden=!live && !replay;
    followState(live);
    var replayPoint=null;
    id("follow").onclick=function(){ followState(!follow); var point=replay?replayPoint:last; if(follow && point) centerVisible(point,Math.max(15,map.getZoom())); };
    map.on("dragstart", function(){userMoved=true;if(live || replay)followState(false);});
    // A pinch or explicit zoom before delayed route data arrives also owns the view.
    id("map").addEventListener("touchstart",function(){userMoved=true;},{passive:true});
    id("map").addEventListener("pointerdown",function(){userMoved=true;},{passive:true});
    id("map").addEventListener("keydown",function(){userMoved=true;});
    map.on("zoomstart",function(){if(!pendingInitialFit)userMoved=true;});
    window.addEventListener("resize",function(){ map.invalidateSize({animate:false,pan:false});updateViewport();initialFit();drawLayerIcon(); });
    function marker(point,end) {
        return L.marker(point,{interactive:false,keyboard:false,title:end?"终点":"起点",
            icon:L.divIcon({className:"route-pin "+(end?"finish":"start"),iconSize:[24,24],
                iconAnchor:[12,12],html:"<span></span>"})}).addTo(map);
    }
    function newLine(points) {
        var dark = query.get("theme") === "dark";
        return [L.polyline(points,{color:dark?"#18211f":"#fff",weight:7,opacity:.94,interactive:false,smoothFactor:1}).addTo(map),
            L.polyline(points,{color:replay?"#8a978b":dark?"#b6d0a9":"#3d6049",weight:4,opacity:1,interactive:false,smoothFactor:1}).addTo(map)];
    }
    var courseBounds=null, courseStrokes=[], courseRenderer=null, courseData=null;
    function updateFitAvailable(){
        id("fit").disabled=!(bounds.isValid() || (courseBounds && courseBounds.isValid()));
    }
    updateFitAvailable();
    // Select adjacent world copies across the date line, including between disconnected segments.
    // A static recording keeps its original first longitude so its replay shares the same world.
    function displayPaths(segments,reference) {
        var paths=[];
        if(!Array.isArray(segments))return paths;
        segments.forEach(function(segment){
            if(!Array.isArray(segment))return;
            var path=[];
            function finish(){
                if(path.length)paths.push(path);
                path=[];
            }
            segment.forEach(function(point){
                if(!Array.isArray(point) || typeof point[0]!=="number" || typeof point[1]!=="number" ||
                   !isFinite(point[0]) || !isFinite(point[1]) || Math.abs(point[0])>90){finish();return;}
                var lon=reference===null?point[1]:point[1]+360*Math.round((reference-point[1])/360);
                reference=lon;path.push([point[0],lon]);
            });
            finish();
        });
        return paths;
    }
    function drawCourse(segments,near) {
        courseStrokes.forEach(function(line){map.removeLayer(line);});
        courseStrokes=[];courseBounds=null;
        var paths=displayPaths(segments,near).filter(function(path){return path.length>=2;});
        if(!paths.length){
            if(courseRenderer && map.hasLayer(courseRenderer))map.removeLayer(courseRenderer);
            return;
        }
        if(!courseRenderer){
            var pane=map.createPane("courseLines");pane.style.zIndex=385;pane.style.pointerEvents="none";
            courseRenderer=L.canvas({pane:"courseLines",padding:.15});
        }
        courseBounds=L.latLngBounds(paths);
        var dark=query.get("theme")==="dark";
        var options={renderer:courseRenderer,interactive:false,smoothFactor:1,lineCap:"round"};
        courseStrokes=[
            L.polyline(paths,Object.assign({},options,{color:dark?"#243044":"#fff",weight:7,opacity:.92})).addTo(map),
            L.polyline(paths,Object.assign({},options,{color:dark?"#c3b1ff":"#664fa4",weight:4,dashArray:"8 6",opacity:1})).addTo(map)
        ];
    }
    window.setCourseOverlay=function(segments) {
        courseData=Array.isArray(segments)?segments:null;
        drawCourse(courseData,last?last[1]:map.getCenter().lng);
        updateFitAvailable();
    };
    function staticRoute(runs) {
        var points=0;
        displayPaths(runs,null).forEach(function(run) {
            points+=run.length;
            run.forEach(function(p){bounds.extend(p);});
            if(!first) first=run[0]; last=run[run.length-1];
            if(run.length===1) L.circleMarker(run[0],{radius:3,color:"white",weight:2,fillColor:"#3d6049",fillOpacity:1}).addTo(map);
            else newLine(run);
        });
        if(!last) { setLayer(false); routeError="这次骑行没有定位点"; showMessage(); return; }
        updateFitAvailable();
        startPin=marker(first,false); if(points>1)endPin=marker(last,true);
        if (query.has("lat") && query.has("lon")) {
            var p=[Number(query.get("lat")),Number(query.get("lon"))];
            if(isFinite(p[0]) && isFinite(p[1])) {
                p[1]+=360*Math.round((bounds.getCenter().lng-p[1])/360);
                L.circleMarker(p,{radius:8,weight:3,color:"white",fillColor:"#156aca",fillOpacity:1}).addTo(map)
                    .bindTooltip("所选时刻",{permanent:true,direction:"top",offset:[0,-9]});
                pendingFocus=p;
            }
        }
        initialFit();
        setLayer(false);
        if(query.get("pauseLinks")==="true") requestJson("pause-links.json",function(links){
            displayPaths(links,bounds.getCenter().lng).forEach(function(pair){
                if(pair.length===2 && map.distance(pair[0],pair[1])<=60)
                    L.polyline(pair,{color:"#808982",weight:3,dashArray:"3 5",interactive:false}).addTo(map);
            });
        },function(){});
        if(replay) loadReplay();
        else if(preview)requestJson("replay.json",function(rows){if(rows.length)window.RoadReplay(map,rows,function(){},true)(Infinity,"speed");},function(){});
    }
    var replayUpdate=null, pendingReplay=[Number(query.get("second")),query.get("metric")||"route",query.get("follow")==="true"], desiredFollow=false;
    window.setReplay=function(second,metric,wanted,paused) {
        pendingReplay=[second,metric,wanted,paused];
        if(wanted!==desiredFollow){desiredFollow=wanted;followState(wanted);}
        if(replayUpdate)replayUpdate(second,metric,paused);
    };
    function loadReplay() {
        requestJson("replay.json",function(rows){
            routeRetry=null;routeError="";showMessage();
            replayUpdate=window.RoadReplay(map,rows,function(point){
                replayPoint=point;
                // Missing recorded positions are explained by the native readout, not a map failure.
                // This also keeps a normal trailing pause/save interval from covering the completed route.
                if(routeError) {routeError="";showMessage();}
                if(point && follow) centerVisible(point,map.getZoom());
            });
            window.setReplay.apply(null,pendingReplay);
        },function(){routeError="回放数据未能载入";routeRetry=loadReplay;showMessage();});
    }
    function loadRoute(){
        requestJson("route.json",function(runs){routeRetry=null;routeError="";staticRoute(runs);showMessage();},
            function(){setLayer(false);routeError="骑行路线未能载入";routeRetry=loadRoute;showMessage();});
    }
    var time=0, row=0, priorTime=0, segment=null, strokes, tail=[], fetching=false, timer, lastUpdate=0, hostActive=true, liveReady=false;
    window.setHostActive=function(value) {
        hostActive=!!value;
        if(!hostActive) clearTimeout(timer);
        else {
            initialFit();
            if(live && pendingRideCenter && follow)centerRider(Math.max(15,map.getZoom()));
            if(live && liveReady)refresh();
        }
    };
    function append(batch) {
        var changed=false;
        function flush() {
            if(!changed)return;
            if(!strokes) strokes=newLine(tail);
            else strokes.forEach(function(line){line.setLatLngs(tail);});
            changed=false;
        }
        batch.forEach(function(r) {
            time=r[0]; row=r[1];
            if(r.length===4 || (r.length>=5 && (typeof r[3]!=="number" || typeof r[4]!=="number" ||
               !isFinite(r[3]) || !isFinite(r[4]) || Math.abs(r[3])>90))){
                flush();strokes=null;tail=[];segment=null;return;
            }
            if(r.length<5)return;
            var lng=r[4];
            if(last)lng+=360*Math.round((last[1]-lng)/360);
            var p=[r[3],lng];
            var cut=segment!==r[2] || time-priorTime>5000 || time<priorTime;
            if(cut) { flush(); strokes=null;tail=[]; }
            if(!last || cut || last[0]!==p[0] || last[1]!==p[1]) {
                // Completed chunks retain their projected geometry while new fixes arrive.
                if(tail.length>=256) { flush();tail=[tail[tail.length-1]];strokes=null; }
                tail.push(p);changed=true;
            }
            if(!first)first=p;
            bounds.extend(p);last=p;priorTime=time;segment=r[2];lastUpdate=Date.now();
        });
        flush();
    }
    function refresh() {
        clearTimeout(timer);
        if(fetching || document.hidden || !hostActive)return;
        fetching=true;
        requestJson("track.json?t="+time+"&row="+row,function(batch) {
            fetching=false;append(batch);
            if(batch.length===1200) { if(hostActive && !document.hidden)timer=setTimeout(refresh,0); return; }
            routeError=last ? "" : "正在等待本次骑行的定位";
            if(last) {
                if(!initialized) {
                    if(courseBounds && Math.abs(courseBounds.getCenter().lng-last[1])>180)drawCourse(courseData,last[1]);
                    if(follow)centerRider(16);
                    updateFitAvailable();
                    startPin=marker(first,false);
                    endPin=L.marker(last,{interactive:false,icon:L.divIcon({className:"rider-dot",html:"<span></span>",iconSize:[34,34],iconAnchor:[17,17]})}).addTo(map);
                    initialized=true;
                } else if(batch.length) {
                    endPin.setLatLng(last);
                    var position=map.latLngToContainerPoint(last), size=map.getSize();
                    if(follow && (position.x<size.x*.34 || position.x>size.x*.66 || position.y<viewport.visible*.34 || position.y>viewport.visible*.66))centerVisible(last,map.getZoom());
                }
                var fresh=time-priorTime<=5000 && Date.now()-lastUpdate<=5500;
                var dot=endPin.getElement();if(dot)dot.classList.toggle("stale",!fresh);
                setLayer(false);
                if(!fresh)routeError="显示最近一次定位";
            }
            showMessage();
            if(hostActive && !document.hidden)timer=setTimeout(refresh,1800);
        },function(){fetching=false;routeError="暂时无法读取轨迹，正在重试";showMessage();if(hostActive && !document.hidden)timer=setTimeout(refresh,3500);});
    }
    loadPacks(function() {
        applyPreference();packsReady=true;
        if(mode==="area") {
            var p=packs.find(function(item){return item.id===query.get("pack");});
            if(!p){routeError="找不到这个离线地图包";showMessage();return;}
            var b=p.bounds;
            bounds.extend([b[1],b[0]]);bounds.extend([b[3],b[2]<b[0]?b[2]+360:b[2]]);
            updateFitAvailable();
            last=[b[1],b[0]];
            selector.value="pack-"+p.id;selector.hidden=true;fit();setLayer(false);
            map.setMaxBounds(bounds.pad(.18));
            map.setZoom(Math.min(p.max,map.getZoom()+.75),{animate:false});
        } else if(live) {
            var initialPack=selector.value==="offline"?autoPack():packForKey(selector.value);
            if(initialPack && !userMoved)map.setView(packBounds(initialPack,map.getCenter().lng).getCenter(),
                Math.max(initialPack.min,Math.min(13,initialPack.max)),{animate:false});
            setLayer(false);liveReady=true;refresh();
            document.addEventListener("visibilitychange",function(){if(!document.hidden && hostActive) refresh(); else clearTimeout(timer);});
        } else loadRoute();
    });
})();
