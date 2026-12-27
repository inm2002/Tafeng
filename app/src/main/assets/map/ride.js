(function () {
    "use strict";
    var query = new URLSearchParams(location.search), mode = query.get("mode"), live = mode === "live", trim = mode === "trim", preview = mode === "preview", replay = mode === "replay";
    var terrainLibrary=mode==="terrain-library";
    if(terrainLibrary)mode="terrain";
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
    // In course-up mode the map is larger than the screen in both axes. SVG
    // avoids clearing two oversized retina canvases for each camera move.
    var useSvg=live && L.Browser.svg;
    var map = L.map("map", {preferCanvas:!useSvg, zoomControl:false, minZoom:0, maxZoom:21, zoomSnap:.25,
        fadeAnimation:!reducedMotion,zoomAnimation:!reducedMotion,markerZoomAnimation:!reducedMotion,
        dragging:!preview, touchZoom:!preview, doubleClickZoom:!preview, scrollWheelZoom:!preview, keyboard:!preview});
    map.setView([30,110],4,{animate:false});
    map.attributionControl.setPrefix(false);
    var camera=live?window.rideHeadingCamera(map,reducedMotion):null;
    var directLive=false, inputEnabled=false, tapTimer=0, skipTap=false;
    var fixReady=query.get("fixReady")!=="false";
    if(camera)window.setRideDirection=function(courseUp,moving,bearing,zoom,ready){
        var changed=fixReady!==(ready!==false) || camera.bearing()!==(moving?bearing:null);
        fixReady=ready!==false;
        camera.set(courseUp,moving,bearing);
        if(changed && landmarks)landmarks.refresh();
        var desired=moving && Number.isFinite(zoom) && zoom>=16.5 && zoom<=18 ? zoom : null;
        if(desired!==targetZoom){targetZoom=desired;planScale();}
    };
    window.adjustMapZoom=function(delta) {
        if((directLive ? !inputEnabled : browsing===false) || preview || !hostActive || delta!==1 && delta!==-1)return false;
        if(directLive)detachLive();
        map.setZoom(map.getZoom()+delta,{animate:false});return true;
    };
    id("accessIn").onclick=function(){window.adjustMapZoom(1);};
    id("accessOut").onclick=function(){window.adjustMapZoom(-1);};
    id("mapAccess").hidden=preview;
    L.control.scale({imperial:false, maxWidth:65}).addTo(map);
    function id(key) { return document.getElementById(key); }
    if(mode==="terrain-select") {
        var selectionFrame=document.createElement("div");
        selectionFrame.className="terrain-select-frame";
        selectionFrame.setAttribute("aria-hidden","true");
        map.getContainer().appendChild(selectionFrame);
        window.selectedTerrainBounds=function(){
            var panel=map.getContainer().getBoundingClientRect(),frame=selectionFrame.getBoundingClientRect();
            if(frame.width<=0 || frame.height<=0)return null;
            var nw=map.containerPointToLatLng([frame.left-panel.left,frame.top-panel.top]);
            var se=map.containerPointToLatLng([frame.right-panel.left,frame.bottom-panel.top]);
            if(se.lng-nw.lng>=360)return [-180,se.lat,180,nw.lat];
            return [nw.wrap().lng,se.lat,se.wrap().lng,nw.lat];
        };
        if(query.has("lat") && query.has("lon"))map.setView([+query.get("lat"),+query.get("lon")],11,{animate:false});
    }
    var selector = id("roads"), source = id("source"), bounds = L.latLngBounds([]), first, last, startPin, endPin;
    var oldSource=query.get("source") || "vector",oldPack=oldSource.indexOf("pack-")===0;
    var preference=["vector","street","cycle"].indexOf(oldSource)>=0 ? oldSource : "vector";
    var policy,priority=query.get("priority") || (oldSource==="offline" || oldPack?"offline":"online");
    var region=query.get("region") || (oldPack?oldSource.slice(5):"");
    var layers = {}, packs = [], selected = "", slow, failure = "", follow = live, initialized = false;
    var packsReady=false, packReadError=false, packRequest=0, catalogKey="", browsing=null, messageKey="", action="", unsupported=false, sparsePack=false;
    var liveLayerReady=!live, liveLayerFallback;
    var osm = "© OpenStreetMap contributors", credit = "", active, routeError = "", routeRetry=null, coverage = "", locationHint="";
    var obscuredFraction=window.RoadViewport.fraction(query.get("obscured")), viewport, viewportKey="";
    var pendingInitialFit=true, userMoved=false, pendingFocus=null, trackChecked=false;
    function updateViewport() {
        var size=camera?camera.screenSize():map.getSize();
        viewport=window.RoadViewport.layout(size.x,size.y,obscuredFraction,preview);
        // In a small import/detail map the tool strip and the offline retry
        // button can otherwise cover the start or finish of a diagonal route.
        if(mode==="full" && !obscuredFraction && size.y<=260) {
            viewport.topLeft=[22,20];
            viewport.bottomRight=[Math.min(74,size.x*.3),Math.min(76,size.y*.43)];
        }
        if(live) {
            // Frame the overview within the unobscured area between native guidance and map tools.
            var wide=size.x>size.y;
            viewport.topLeft=wide?[Math.min(330,size.x*.42),25]:[30,Math.min(122,size.y*.28)];
            viewport.bottomRight=[Math.min(78,size.x*.2),wide?42:Math.min(136,size.y*.27)];
            if(directLive) {
                viewport.topLeft=wide?[Math.min(420,size.x*.51),25]:[30,Math.min(184,size.y*.32)];
                viewport.bottomRight=[Math.min(80,size.x*.21),wide?48:Math.min(112,size.y*.23)];
            }
        }
        var key=[size.x,size.y,viewport.covered].join(":");
        if(key===viewportKey)return;
        viewportKey=key;
        // WebView media queries can keep the initial compact layout after a resize.
        // Place the live controls using the same visible bounds as the camera.
        if(live) {
            document.body.classList.toggle("live-wide",wide);
            document.body.classList.toggle("live-short",size.y<=340);
        }
        document.body.style.setProperty("--map-obscured-bottom",viewport.covered+"px");
        document.body.style.setProperty("--map-visible-height",viewport.visible+"px");
        document.body.classList.toggle("sheet-map",obscuredFraction>0);
        document.body.classList.toggle("sheet-compact",viewport.compact);
        document.body.classList.toggle("sheet-hidden",viewport.hidden);
    }
    // The Leaflet camera owns the viewport. MapLibre is only a basemap here;
    // applying GL padding would misalign it with the recorded route overlay.
    function centerVisible(point,zoom,smooth) {
        updateViewport();
        if(viewport.hidden || !hostActive)return;
        var projected=map.project(point,zoom);
        projected.y+=viewport.covered/2;
        map.setView(map.unproject(projected,zoom),zoom,{animate:!!smooth && !reducedMotion});
    }
    function initialFit() {
        // A live route can be delivered before the first track request finishes.
        // Only an empty track warrants a preview and only until the user takes control.
        if(live && (!trackChecked || last || !courseBounds || browsing!==false || !follow || directLive && camera.pointerCount()))return;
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
        if(packsReady && (policy || selector.value==="offline")){setLayer(false);checkCoverage();}
    };
    updateViewport();
    function showMessage() {
        var text = routeRetry || terrainLibrary && routeError ? routeError : coverage || failure || routeError;
        if(live && !directLive && browsing && !text)text=locationHint;
        action="";
        if(!preview){
            if(routeRetry)action="route";
            else if(terrainLibrary && routeError)action="";
            else if(coverage)action="coverage";
            else if(failure){
                if(selected==="offline" && packReadError)action="packs";
                else action=unsupported || sparsePack?"layers":"retry";
            }
        }
        if(mode==="area" && action==="layers")action="";
        if(trim && trimHint && !routeRetry){text=trimHint;action="";}
        var key=text+"|"+action;
        if(key===messageKey)return;
        messageKey=key;
        id("status").textContent = text;
        // A GPX preview can be just 180 dp high. Keep the full status for
        // accessibility, and use one compact retry control in that space.
        var tileRetry=mode==="full" && action==="retry" && text===failure;
        id("message").classList.toggle("tile-retry",tileRetry);
        if(trim)id("message").classList.toggle("trim-hint",!!trimHint && text===trimHint);
        if (tileRetry)
            id("retry").dataset.reason = text.indexOf("当前无网络")===0 ? "无网络" : "底图不全";
        else delete id("retry").dataset.reason;
        id("message").hidden = !text;
        document.body.classList.toggle("map-error",!!text);
        id("retry").hidden = !action;
        id("retry").textContent=action==="coverage" ? "查看范围" : action==="layers" ? "选择图层" : "重试";
    }
    function escapeHtml(text) { var span = document.createElement("span"); span.textContent = text || ""; return span.innerHTML; }
    function register(key, url, options, title, attribution) {
        var layer = L.tileLayer(url, Object.assign({updateWhenIdle:true, keepBuffer:0, maxZoom:21,
            attribution:'<a href="#credits" class="credit">' + escapeHtml(attribution) + '</a>'}, options));
        layers[key] = {layer:layer,title:title,credit:attribution,shortCredit:attribution};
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
        layers.vector={layer:vector,title:"标准地图",shortCredit:"OpenFreeMap · © OpenMapTiles · © OpenStreetMap contributors",credit:"OpenFreeMap · OpenMapTiles · © OpenStreetMap contributors · ODbL 1.0 · openfreemap.org · openstreetmap.org/copyright。Positron / Dark 样式源自 CartoDB Basemaps（Stamen、Paul Norman），CC BY 3.0；OpenMapTiles 样式设计 CC BY 4.0。本应用调整了配色与中文标注。"};
    }
    document.addEventListener("click", function (e) {
        if (e.target.closest && e.target.closest(".credit")) {
            e.preventDefault();
            var details = credit;
            if (!policy && selected === "cycle") details += " · 瓦片托管：OpenStreetMap France";
            if (!policy && (selected === "cycle" || selected === "street")) details += " · 数据许可 ODbL 1.0";
            if (!policy && selected === "pack-f8583ab82fe9b888bb92fb991a3d9d3f02b96dc175e5386418f1d4eb8d0a8c43")
                details += " · 西湖地图由踏风团队制图，图像许可 CC BY 4.0，源数据许可 ODbL 1.0。";
            id("creditText").textContent = details;
            id("terrainCredit").hidden=!terrainShade || !map.hasLayer(terrainShade);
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
    var landmarks=window.mapLandmarks(map, camera, requestJson, function(){
        return {following:live && follow, height:viewport && viewport.visible, active:hostActive, compact:preview,
            fix:live && fixReady && priorRow && time-priorTime<=5000 && Math.abs(Date.now()-priorTime)<=6000?last:null,
            mode:mode, guidance:directLive && viewport};
    });
    var tilePixels=Number(query.get("pixels")) || 256;
    function packTileUrl(p) {
        var path="tiles/"+p.id+"/{z}/{x}/{y}";
        return p.mapsforge ? path+"?pixels="+tilePixels+(query.get("theme")==="dark"?"&theme=dark":"")+(live?"&rideNames=1":"") : path;
    }
    window.setOfflineTilePixels=function(pixels) {
        if([256,384,512,768].indexOf(pixels)<0 || pixels===tilePixels)return;
        tilePixels=pixels;
        if(policy && packsReady){policy.refreshLocal();return;}
        packs.forEach(function(p){
            var entry=layers["pack-"+p.id];
            if(!p.mapsforge || !entry)return;
            // GridLayer.redraw() uses the fractional camera zoom literally. Reattaching
            // the layer lets Leaflet select its integer tile grid while preserving the camera.
            entry.layer.setUrl(packTileUrl(p),true);
            if(active===entry.layer){map.removeLayer(active);active.addTo(map);}
        });
    };
    function loadPacks(next) {
        var request=++packRequest;
        requestJson("packs.json", function (data) {
            if(request!==packRequest)return;
            var changed=packReadError || catalogKey!==JSON.stringify(data);
            packReadError=false;
            if(!changed){next(false);return;}
            catalogKey=JSON.stringify(data);
            packs = data;
            if(mode==="area")data.forEach(function (p) {
                var key="pack-" + p.id;
                var options={minZoom:Math.max(0,p.min-2),minNativeZoom:p.min, maxNativeZoom:p.mapsforge?21:p.max};
                if(p.mapsforge) options.className="offline-vector-tiles";
                if(p.bounds[0]<=p.bounds[2]) options.bounds=[[p.bounds[1],p.bounds[0]],[p.bounds[3],p.bounds[2]]];
                if(!layers[key]){
                    register(key,packTileUrl(p),options,p.name,p.credit || ("离线地图 · "+p.name));
                    if(p.mapsforge)landmarks.watchArea(layers[key].layer,p.id);
                }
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
    function visibleBounds() {
        if(camera){
            var screen=camera.screenSize();
            return L.latLngBounds([[0,0],[screen.x,0],[screen.x,screen.y],[0,screen.y]].map(function(p){
                return map.containerPointToLatLng(camera.fromScreen(p));
            }));
        }
        var size=map.getSize(),height=viewport.visible || size.y;
        return L.latLngBounds(map.containerPointToLatLng([0,0]),map.containerPointToLatLng([size.x,height]));
    }
    function offlineFocus() {
        if(camera){var pos=map.getCenter();return follow && last?last:[pos.lat,pos.lng];}
        var size=map.getSize(),center=map.containerPointToLatLng([size.x/2,(viewport.visible || size.y)/2]);
        return live && follow && last ? last : [center.lat,center.lng];
    }
    function checkCoverage() {
        if(policy)return;
        coverage="";
        var p=packForKey(selected);
        if(p) {
            var view=visibleBounds(), extent=packBounds(p,view.getCenter().lng), point=offlineFocus();
            var atPoint=contains(p,point[0],point[1]);
            source.textContent=mode==="area" || atPoint ? p.name : "离线底图";
            if(!view.intersects(extent))coverage="已超出这个地区的覆盖范围";
            else if(map.getZoom()<Math.max(0,p.min-2))coverage="放大后可查看此离线地图";
            else if(mode!=="area" && !atPoint)coverage="仅部分视野有离线地图";
        }
        showMessage();
    }
    map.on("moveend",function(){
        if(packsReady && (policy || selector.value==="offline"))setLayer(false);
        checkCoverage();
    });
    function setLayer(force) {
        // The first camera move also emits moveend. Don't start the basemap
        // from that callback before Leaflet has drawn the rider and track.
        if(!liveLayerReady)return;
        if(policy){policy.apply(priority,preference,region,force);return;}
        var p=packForKey("pack-"+query.get("pack")),key=p?"pack-"+p.id:"offline";
        if(key===selected && !force)return;
        clearTimeout(slow);
        unsupported=false;sparsePack=false;
        if(active)map.removeLayer(active);
        active=null;selected=key;coverage="";
        document.body.classList.toggle("vector-map",key==="vector");
        var entry=layers[key];
        if(!entry) {
            source.textContent=key==="vector" ? "标准地图" : "离线底图";
            unsupported=true;credit="";
            failure=key==="vector" ? "此设备无法显示标准地图" : packReadError?"离线地区列表未能载入":
                packs.length?"这里暂无已下载的离线地图":"手机中还没有离线地区";
            showMessage();return;
        }
        active=entry.layer;credit=entry.credit;map.setMinZoom(0);
        source.textContent=entry.title;failure="";showMessage();
        try { active.addTo(map);checkCoverage(); }
        catch(e) {unsupported=true;failure=key==="vector"?"此设备无法显示标准地图":"此图层暂不可用";showMessage();return;}
    }
    function chooseSource(key) {
        if(!policy || key==="offline" || key===preference)return;
        preference=key;
        applyPreference();setLayer(false);
        if(androidAssets)location.href="/map/select-source?source="+encodeURIComponent(key);
    }
    function applyPreference() {
        selector.value=mode==="area"?"offline":preference;
    }
    window.setPreferredMapSource=function(key) {
        if(mode==="area" || typeof key!=="string")return;
        window.setMapPolicy(key==="offline" || key.indexOf("pack-")===0 ? preference:key,
            key==="offline" || key.indexOf("pack-")===0?"offline":priority,key.indexOf("pack-")===0?key.slice(5):region);
    };
    selector.onchange=function(){chooseSource(selector.value);};
    function closeLayers() {
        if(id("layerSheet").hidden)return;
        id("layerSheet").hidden=true; id("layers").setAttribute("aria-expanded","false"); id("layers").focus();
    }
    var androidAssets=location.hostname==="appassets.androidplatform.net", localShadePreference=null;
    if(priority && mode!=="area"){
        policy=new window.RoadMapPolicy(map,{packs:function(){return packs;},layers:layers,packBounds:packBounds,
            labels:landmarks.setCells,
            contains:contains,visibleBounds:visibleBounds,focus:offlineFocus,tileUrl:packTileUrl,escape:escapeHtml,
            report:function(title,status,credits,actual){
                source.textContent=title;failure=status;coverage="";credit=credits;selected=actual || "";
                document.body.classList.toggle("vector-map",actual==="vector");showMessage();
            }});
    }
    window.setMapPolicy=function(style,order,pack){
        if(!policy || ["vector","cycle","street"].indexOf(style)<0 || ["offline","online"].indexOf(order)<0)return;
        preference=style;priority=order;region=pack || "";applyPreference();if(packsReady)setLayer(false);
        refreshLayerPicker();
    };
    window.refreshMapCatalog=function(){
        // The native catalog can change while the first packs.json is still in
        // flight. Replace the outdated request but keep its startup callback.
        // loadPacks ignores older responses via packRequest.
        if(!packsReady){loadPacks(startWithPacks);return;}
        loadPacks(function(changed){
            if(!changed)return;
            landmarks.invalidate();
            if(policy)policy.refreshLocal();
            else setLayer(true);
        });
    };
    var terrainAvailable=false, terrainEnabled=false, terrainShade=null, terrainVersion=0, terrainRevision=0, coverageFrame=null, boundaryVersion=0;
    function paintTerrain() {
        if(!terrainAvailable || !terrainEnabled) {
            if(terrainShade && map.hasLayer(terrainShade))map.removeLayer(terrainShade);
            return;
        }
        if(!terrainShade) {
            var pane=map.createPane("terrainShade");pane.style.zIndex=370;pane.style.pointerEvents="none";
            terrainShade=L.tileLayer("terrain/{z}/{x}/{y}.png?r="+terrainRevision,{pane:"terrainShade",minZoom:11,maxZoom:21,
                minNativeZoom:12,maxNativeZoom:12,opacity:.8,
                attribution:'<a href="#credits" class="credit">地形 · Mapzen</a>'});
        }
        if(!map.hasLayer(terrainShade))terrainShade.addTo(map);
    }
    // At route overview scale, distinguish cached and missing cells even on level ground.
    function loadTerrainCoverage() {
        if(mode!=="terrain" && mode!=="terrain-select")return;
        var request=++boundaryVersion;
        requestJson("terrain-coverage.json",function(cells){
            if(request!==boundaryVersion)return;
            if(coverageFrame && map.hasLayer(coverageFrame))map.removeLayer(coverageFrame);
            coverageFrame=null;
            if(terrainLibrary)bounds=L.latLngBounds([]);
            if(!Array.isArray(cells) || !cells.length){
                if(terrainLibrary){routeError="手机中还没有沿线高程";updateFitAvailable();showMessage();}
                return;
            }
            var frame=L.layerGroup();coverageFrame=frame;
            var near=first?first[1]:null;
            cells.forEach(function(cell){
                var x=cell[0], y=cell[1], cached=cell[2];
                var nw=map.unproject([x*256,y*256],12), se=map.unproject([(x+1)*256,(y+1)*256],12);
                if(near===null)near=nw.lng;
                var shift=360*Math.round((near-(nw.lng+se.lng)/2)/360);
                var region=L.latLngBounds([nw.lat,nw.lng+shift],[se.lat,se.lng+shift]);
                if(terrainLibrary)bounds.extend(region);
                L.rectangle(region,{interactive:false,
                    weight:1.3,color:cached?"#507b5d":"#676763",dashArray:cached?null:"5 4",
                    fillOpacity:cached ? 0.055 : 0.02}).addTo(frame);
            });
            showCoverageFrame();
            if(terrainLibrary){routeError="";routeRetry=null;updateFitAvailable();initialFit();setLayer(false);showMessage();}
        },function(){if(terrainLibrary){routeRetry=loadTerrainCoverage;routeError="高程覆盖暂时无法读取";showMessage();}});
    }
    function showCoverageFrame(){
        if(!coverageFrame)return;
        if(map.getZoom()<14 && !map.hasLayer(coverageFrame))coverageFrame.addTo(map);
        else if(map.getZoom()>=14 && map.hasLayer(coverageFrame))map.removeLayer(coverageFrame);
    }
    if(mode==="terrain" || mode==="terrain-select")map.on("zoomend",showCoverageFrame);
    window.refreshTerrainData=function(){loadTerrain();loadTerrainCoverage();};
    function loadTerrain() {
        var request=++terrainVersion;
        requestJson("terrain.json",function(info){
            if(request!==terrainVersion)return;
            var next=Number(info.revision) || 0;
            if(next!==terrainRevision){
                terrainRevision=next;
                if(terrainShade)terrainShade.setUrl("terrain/{z}/{x}/{y}.png?r="+next);
            }
            terrainAvailable=!!info.available;
            terrainEnabled=mode==="terrain" || (localShadePreference===null ? !!info.enabled : localShadePreference);
            paintTerrain();
            refreshLayerPicker();
        },function(){});
    }
    // Android presents these choices above the entire page. The standalone map uses the same model.
    var useNativePicker=query.get("layerPicker")==="native";
    function layerGroups() {
        var base={title:"底图",kind:"base",rows:[]};
        var groups=[base], hints={vector:"道路与中文地名",cycle:"骑行路线与地形",street:"街道与建筑",offline:"按位置使用已下载的地图"};
        Array.from(selector.options).forEach(function(option) {
            var key=option.value;
            if(policy && key==="offline")return;
            base.rows.push({key:key,title:option.textContent,hint:hints[key],chosen:selector.value===key,swatch:key});
        });
        groups.push({title:"叠加图层",kind:"overlays",rows:[{key:"terrainShade",title:"地形阴影",swatch:"terrain",
            hint:mode==="terrain"?"沿线地形预览中始终显示":terrainAvailable?"显示已下载区域的地形起伏":"下载沿线高程后可用",
            chosen:mode==="terrain" || terrainAvailable && terrainEnabled,disabled:mode==="terrain" || !terrainAvailable}]});
        return groups;
    }
    window.chooseMapLayer=function(key) {
        if(mode==="area")return;
        if(key==="terrainShade" && terrainAvailable && mode!=="terrain"){
            terrainVersion++;terrainEnabled=!terrainEnabled;paintTerrain();
            if(androidAssets)location.href="/map/terrain-preference?enabled="+terrainEnabled;
            else localShadePreference=terrainEnabled;
        } else if(Array.from(selector.options).some(function(o){return o.value===key;}))chooseSource(key);
        refreshLayerPicker();
    };
    window.closeNativeMapLayers=function(){id("layers").setAttribute("aria-expanded","false");};
    function refreshLayerPicker() {
        if(!id("layerSheet").hidden)renderLayers();
    }
    function renderLayers() {
        var list=id("layerList"),focusKey=document.activeElement && document.activeElement.getAttribute("data-layer-key"),scroll=list.scrollTop;
        list.textContent="";
        layerGroups().forEach(function(group) {
            var section=document.createElement("section"),heading=document.createElement("h2");
            section.className=group.kind+"-group";heading.textContent=group.title;section.appendChild(heading);
            group.rows.forEach(function(row) {
                var button=document.createElement("button");button.className="layer-row"+(row.chosen?" chosen":"");
                button.dataset.layerKey=row.key;
                button.disabled=!!row.disabled;
                var switchRow=row.key==="terrainShade";
                if(switchRow)button.setAttribute("role","switch");
                button.setAttribute(switchRow?"aria-checked":"aria-pressed",String(row.chosen));
                button.innerHTML='<span class="swatch '+row.swatch+'" aria-hidden="true"></span><span class="details">'+escapeHtml(row.title)+(row.hint?'<small>'+escapeHtml(row.hint)+'</small>':'')+'</span>'+
                    (switchRow?'<span class="layer-switch" aria-hidden="true"></span>':'<span class="check" aria-hidden="true">'+(row.chosen?'✓':'')+'</span>');
                button.onclick=function(){window.chooseMapLayer(row.key);};
                section.appendChild(button);
            });
            list.appendChild(section);
        });
        var prior=focusKey && list.querySelector('[data-layer-key="'+focusKey+'"]');
        if(prior && !prior.disabled)prior.focus({preventScroll:true});
        list.scrollTop=scroll;
    }
    function openLayers() {
        if(mode==="area")return;
        id("layers").setAttribute("aria-expanded","true");
        if(useNativePicker){
            policy.inspect(function(s){
                var params=new URLSearchParams({actual:s.actual || "",mixed:String(!!s.mixed)});
                if(s.known && packsReady && !packReadError)params.set("covered",s.pack || "");
                location.href="https://appassets.androidplatform.net/map/open-layers?"+params;
            });
        } else {
            renderLayers();id("layerSheet").hidden=false;id("closeLayers").focus();
        }
        loadTerrain();
        if(packsReady)loadPacks(function(changed){
            if(!changed)return;
            applyPreference();policy.refreshLocal();refreshLayerPicker();
        });
    }
    id("layers").onclick=openLayers;
    id("closeLayers").onclick=closeLayers;
    id("layerSheet").onclick=function(e){if(e.target===this)closeLayers();};
    document.addEventListener("keydown",function(e){
        if(id("layerSheet").hidden)return;
        if(e.key==="Escape"){e.preventDefault();closeLayers();}
        if(e.key==="Tab"){
            var buttons=id("layerSheet").querySelectorAll("button:not(:disabled)"), edge=e.shiftKey?buttons[0]:buttons[buttons.length-1];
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
        if(camera)camera.fit();
        map.invalidateSize({animate:false,pan:false});
        updateViewport();
        var extent=L.latLngBounds([]);
        if(trim && trimBounds)extent.extend(trimBounds);
        else if(bounds.isValid())extent.extend(bounds);
        if(courseBounds && courseBounds.isValid()) {
            if(mode==="area" && bounds.isValid() && bounds.intersects(courseBounds)) {
                // A route preview starts on its relevant portion of a provincial pack.
                extent=L.latLngBounds([Math.max(bounds.getSouth(),courseBounds.getSouth()),
                    Math.max(bounds.getWest(),courseBounds.getWest())],
                    [Math.min(bounds.getNorth(),courseBounds.getNorth()),Math.min(bounds.getEast(),courseBounds.getEast())]);
            } else extent.extend(courseBounds);
        }
        if(viewport.hidden || !hostActive)return false;
        if(!extent.isValid()) {
            if(!drawOrigin)return false;
            centerVisible(drawOrigin.point,drawOrigin.zoom);
            pendingInitialFit=false;
            return true;
        }
        var topLeft=viewport.topLeft,bottomRight=viewport.bottomRight;
        if(trim) {
            // Leave room for the native endpoint selector, the two pins and the fit button.
            var height=map.getSize().y;
            topLeft=[30,Math.min(92,height*.3)];bottomRight=[32,Math.min(78,height*.25)];
        } else if(directLive)bottomRight=liveBottomPadding();
        else if(live && browsing===false && !last) {
            // The follow camera extends its surface beyond the screen to keep the
            // rider low. Do not count this hidden strip as space for the course.
            var screen=camera.screenSize(),extra=map.getSize().subtract(screen),wide=screen.x>screen.y;
            topLeft=wide?[Math.min(340,screen.x*.46),24]:[30,Math.min(225,screen.y*.36)];
            bottomRight=wide?[70,Math.min(124,screen.y*.36)]:[30,Math.min(240,screen.y*.36)];
            bottomRight=L.point(bottomRight).add(extra);
        }
        map.fitBounds(extent,{paddingTopLeft:topLeft,paddingBottomRight:bottomRight,maxZoom:17,animate:false});
        pendingInitialFit=false;
        return true;
    }
    function followState(value) {
        follow=value; id("follow").classList.toggle("active",value); id("follow").setAttribute("aria-pressed",String(value));
        if(camera)camera.follow(value);
        landmarks.refresh();
    }
    var pendingRideCenter=false, rideZoom=17.5, targetZoom=null, scaleTimer=0;
    function scaleAllowed(){
        return directLive && follow && !browsing && last && hostActive && !document.hidden &&
            !viewport.hidden && !camera.pointerCount() && !zooming && targetZoom!=null && rideZoom!==targetZoom;
    }
    function planScale(){
        clearTimeout(scaleTimer);scaleTimer=0;
        if(!scaleAllowed())return;
        // Show an approaching junction promptly. Wait for a steady stretch before pulling back.
        scaleTimer=setTimeout(function(){
            scaleTimer=0;
            if(!scaleAllowed())return;
            rideZoom=targetZoom;
            centerVisible(last,rideZoom,true);
        },targetZoom>rideZoom ? 500 : 3500);
    }
    function liveBottomPadding(){
        // In direct mode the map keeps its leading offset during a gesture. Only
        // the part of the enlarged north-up surface inside the WebView is visible.
        return L.point(viewport.bottomRight).add(map.getSize().subtract(camera.screenSize()));
    }
    function centerRider(zoom){
        if(!last)return;
        pendingRideCenter=!hostActive || viewport.hidden || directLive && (camera.pointerCount()>0 || zooming);
        if(!pendingRideCenter)centerVisible(last,zoom);
    }
    function setInput(enabled) {
        id("mapAccess").hidden=!enabled;
        [map.dragging,map.touchZoom,map.doubleClickZoom,map.scrollWheelZoom,map.keyboard].forEach(function(handler){
            if(handler)handler[enabled?"enable":"disable"]();
        });
    }
    window.setMapBrowsing=function(enabled) {
        if(directLive)return;
        var wasBrowsing=browsing;browsing=!!enabled && !preview;
        setInput(browsing);
        document.body.classList.toggle("instrument-map",!browsing);
        if(camera){camera.browse(browsing);showMessage();}
        if(live && wasBrowsing===true && !browsing){
            // The first track batch can arrive after the rider has already left the overview.
            recordedOverview=false;fitAfterZoom=false;
            closeLayers();followState(true);
            centerRider(Math.max(rideZoom,map.getZoom()));
        }
        if(live && !browsing)initialFit();
    };
    function cancelTap(){clearTimeout(tapTimer);tapTimer=0;}
    function detachLive(){
        if(!directLive || !inputEnabled || !hostActive)return;
        cancelTap();skipTap=true;
        takeCamera();
        if(!follow)return;
        pendingRideCenter=false;browsing=true;
        followState(false);
        planScale();
        if(useNativePicker)location.href="/map/live-detached";
    }
    if(live)window.setLiveMapState=function(enabled,detached,tools){
        var first=!directLive;
        enabled=!!enabled;detached=!!detached;
        if(first) {
            directLive=true;
            document.body.classList.add("direct-live");
            id("follow").hidden=true;
            // Never resize the geographic surface in response to a drag or its
            // native acknowledgement. Both would move the point under the finger.
            camera.browse(false);
            updateViewport();
        }
        if(first || inputEnabled!==enabled){inputEnabled=enabled;setInput(enabled);}
        if(!enabled)cancelTap();
        document.body.classList.toggle("instrument-map",!enabled || !tools);
        browsing=detached;
        if(detached && follow) {
            pendingRideCenter=false;
            followState(false);
        } else if(!detached && !follow) {
            recordedOverview=false;fitAfterZoom=false;
            map.stop();followState(true);
            if(last)centerRider(rideZoom);
            else {pendingInitialFit=true;userMoved=false;}
        }
        showMessage();
        if(!detached)initialFit();
        if(first || detached || !scaleTimer)planScale();
    };
    var zooming=false, fitAfterZoom=false;
    id("fit").onclick=function(){
        if(directLive)detachLive();
        else {userMoved=true;followState(false);}
        if(zooming)fitAfterZoom=true;else fit();
    };
    if(mode==="area" || terrainLibrary){id("fit").title="查看覆盖范围";id("fit").setAttribute("aria-label","查看覆盖范围");}
    id("follow").hidden=!live && !replay;
    followState(live);
    var replayPoint=null;
    id("follow").onclick=function(){ followState(!follow); var point=replay?replayPoint:last; if(follow && point) centerVisible(point,Math.max(live?rideZoom:15,map.getZoom())); };
    function takeCamera(){userMoved=true;trimFitRequested=false;fitAfterZoom=false;recordedOverview=false;}
    map.on("dragstart", function(){
        if(directLive){detachLive();return;}
        takeCamera();if(live || replay)followState(false);
    });
    // A pinch or explicit zoom before delayed route data arrives also owns the view.
    function legacyInput(){if(!directLive)takeCamera();}
    id("map").addEventListener("touchstart",legacyInput,{passive:true});
    id("map").addEventListener("pointerdown",legacyInput,{passive:true});
    if(camera){
        window.addEventListener("pointerdown",cancelTap,{passive:true,capture:true});
        id("map").addEventListener("pointerdown",function(e){
            if(directLive && !inputEnabled)return;
            camera.input(e);
            planScale();
            skipTap=camera.pointerCount()>1;
        },{passive:true});
        function releasePointer(e){
            if(e.type==="pointercancel")skipTap=true;
            camera.release(e);
            if(directLive && follow && !camera.pointerCount()) {
                planScale();
                if(pendingRideCenter)centerRider(rideZoom);
                else if(!last)initialFit();
            }
        }
        window.addEventListener("pointerup",releasePointer,{passive:true});
        window.addEventListener("pointercancel",releasePointer,{passive:true});
        map.on("dblclick",detachLive);
        id("map").addEventListener("wheel",function(e){if(e.deltaY)detachLive();},{passive:true});
        map.on("click",function(e){
            if(!directLive || !inputEnabled || !hostActive || !useNativePicker || skipTap || !e.originalEvent || e.originalEvent.detail>1)return;
            cancelTap();
            // Give Leaflet time to turn a pair of touch clicks into a double tap.
            tapTimer=setTimeout(function(){
                if(inputEnabled && hostActive && !document.hidden && !skipTap)location.href="/map/live-tap";
            },330);
        });
    }
    id("map").addEventListener("keydown",takeCamera);
    map.on("zoomstart",function(){
        zooming=true;
        // Leaflet also emits zoomstart on setView, camera rotation and resize.
        // Only a pinch in progress is user input here.
        if(directLive && map.touchZoom._zooming)detachLive();
        if(!pendingInitialFit || live && browsing && liveReady)userMoved=true;
    });
    map.on("zoomend",function(){
        zooming=false;
        if(fitAfterZoom){fitAfterZoom=false;requestAnimationFrame(function(){if(!directLive || !follow)fit();});}
        else if(directLive && pendingRideCenter && follow)centerRider(rideZoom);
    });
    window.addEventListener("resize",function(){ if(camera)camera.resize();map.invalidateSize({animate:false,pan:false});updateViewport();initialFit();drawLayerIcon(); });
    function marker(point,end,stop) {
        return L.marker(point,{interactive:false,keyboard:false,title:stop?"下一站":end?"终点":"起点",
            icon:L.divIcon({className:"route-pin "+(end?"finish":"start"),iconSize:[24,24],
                iconAnchor:[12,12],html:"<span>"+(stop?"站":trim?(end?"终":"起"):"")+"</span>"})}).addTo(map);
    }
    function newLine(points) {
        var dark = query.get("theme") === "dark";
        if(live)return [
            L.polyline(points,{color:dark?"#18211f":"#faf9f5",weight:10,opacity:1,interactive:false,smoothFactor:1}).addTo(map),
            L.polyline(points,{color:dark?"#8c9f91":"#687f70",weight:4,opacity:1,interactive:false,smoothFactor:1}).addTo(map)
        ];
        return [L.polyline(points,{color:dark?"#18211f":"#fff",weight:7,opacity:.94,interactive:false,smoothFactor:1}).addTo(map),
            L.polyline(points,{color:replay?"#8a978b":dark?"#b6d0a9":"#3d6049",weight:4,opacity:1,interactive:false,smoothFactor:1}).addTo(map)];
    }
    var courseBounds=null, courseStrokes=[], courseRenderer=null, courseData=null, drawOrigin=null;
    function updateFitAvailable(){
        var button=id("fit");
        button.disabled=!(drawOrigin || bounds.isValid() || (courseBounds && courseBounds.isValid()));
        var title=trim?"查看所选路线":mode==="draw"?(courseBounds?"查看绘制路线":"回到绘制起始位置"):null;
        if(title){button.title=title;button.setAttribute("aria-label",title);}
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
            courseRenderer=(useSvg?L.svg:L.canvas)({pane:"courseLines",padding:.15});
        }
        courseBounds=L.latLngBounds(paths);
        var dark=query.get("theme")==="dark";
        var options={renderer:courseRenderer,interactive:false,smoothFactor:1,lineCap:"round"};
        courseStrokes=live?[
            L.polyline(paths,Object.assign({},options,{color:dark?"#10291f":"#fffdf3",weight:12})).addTo(map),
            L.polyline(paths,Object.assign({},options,{color:dark?"#397657":"#103e2b",weight:9})).addTo(map),
            L.polyline(paths,Object.assign({},options,{color:dark?"#90e6b5":"#19734b",weight:6})).addTo(map)
        ]:[
            L.polyline(paths,Object.assign({},options,{color:dark?"#243044":"#fff",weight:7,opacity:.92})).addTo(map),
            L.polyline(paths,Object.assign({},options,{color:dark?"#c3b1ff":"#664fa4",weight:4,dashArray:"8 6",opacity:1})).addTo(map)
        ];
    }
    var guideMarker=null;
    window.setGuidePoint=function(point) {
        landmarks.refresh();
        if(guideMarker){ map.removeLayer(guideMarker); guideMarker=null; }
        if(point)guideMarker=L.circleMarker(point,{radius:live?7:9,color:"#ffffff",weight:3,
            fillColor:live?"#f56735":"#cb682d",fillOpacity:1,interactive:false}).addTo(map);
    };
    if(mode==="draw") window.drawingCenter=function(){
        var center=map.getCenter().wrap();
        return [center.lat,center.lng];
    };
    function drawSketch(segments) {
        var paths=displayPaths(segments,map.getCenter().lng), path=paths[0] || [];
        courseStrokes.forEach(function(line){map.removeLayer(line);});
        courseStrokes=[];
        if(startPin){map.removeLayer(startPin);startPin=null;}
        if(endPin){map.removeLayer(endPin);endPin=null;}
        courseBounds=path.length?L.latLngBounds(path):null;
        if(path.length)startPin=marker(path[0],false);
        if(path.length>1){
            courseStrokes=newLine(path);
            endPin=marker(path[path.length-1],true);
        }
        updateFitAvailable();
    }
    window.setCourseOverlay=function(segments) {
        landmarks.refresh();
        courseData=Array.isArray(segments)?segments:null;
        if(mode==="draw") drawSketch(courseData);
        else {
            drawCourse(courseData,last?last[1]:map.getCenter().lng);
            updateFitAvailable();
            if(live)initialFit();
            if(mode==="area" && bounds.isValid() && courseBounds && !userMoved)fit();
        }
    };
    // During a drag only two indices cross the WebView boundary. The full track stays in this map.
    var trimRuns=[], trimCount=0, trimLine, trimHalo, trimRange, trimFrame, trimBounds, trimFitRequested=false;
    var trimFocus=null, trimFocusRequest=0, trimHint="", trimHintTimer;
    var trimStopPicker=false, trimStopIndex=null, trimLinks=[];
    function trimPoint(path,index) {
        var i=Math.floor(index), a=path[i], b=path[Math.min(i+1,path.length-1)], f=index-i;
        return [a[0]+(b[0]-a[0])*f,a[1]+(b[1]-a[1])*f];
    }
    // Pick on the original edges, never the simplified stroke or dashed links. Project
    // once at zoom zero so subsequent taps only need the current scale and touch point.
    function trimCandidates(point) {
        var center=map.project(point,0), scale=map.getZoomScale(map.getZoom(),0), radius=18/scale, hits=[];
        trimRuns.forEach(function(run){
            if(!run.xy) {
                run.xy=new Float64Array(run.path.length*2);
                run.path.forEach(function(p,i){
                    var xy=map.project(p,0);
                    run.xy[2*i]=xy.x;run.xy[2*i+1]=xy.y;
                });
            }
            var xy=run.xy, best=null;
            for(var i=0;i+3<xy.length;i+=2){
                var x=xy[i]-center.x,y=xy[i+1]-center.y,dx=xy[i+2]-xy[i],dy=xy[i+3]-xy[i+1];
                var length2=dx*dx+dy*dy;
                if(!length2)continue;
                // Adjacent edges form one visit only if their shared point stayed
                // inside the hit area. This also handles a sparse out-and-back GPX.
                if(x*x+y*y>radius*radius)best=null;
                var t=Math.max(0,Math.min(1,-(x*dx+y*dy)/length2));
                var px=x+t*dx,py=y+t*dy,d2=px*px+py*py;
                if(d2>radius*radius || best && d2>=best.d2)continue;
                if(!best){best={};hits.push(best);}
                best.d2=d2;best.index=run.offset+i/2+t;
            }
        });
        if(!hits.length)return [];
        hits.sort(function(a,b){return a.d2-b.d2 || a.index-b.index;});
        var limit=Math.sqrt(hits[0].d2)+5/scale;
        return hits.slice(0,5).filter(function(hit){return hit.d2<=limit*limit;})
            .map(function(hit){return hit.index;}).sort(function(a,b){return a-b;});
    }
    if(trim && useNativePicker){
        function clearTrimHint(){
            if(trimHint){clearTimeout(trimHintTimer);trimHint="";showMessage();}
        }
        id("map").addEventListener("pointerdown",function(e){clearTrimHint();cancelTap();skipTap=!e.isPrimary;},{passive:true});
        id("map").addEventListener("pointercancel",function(){cancelTap();skipTap=true;},{passive:true});
        map.on("dragstart zoomstart dblclick",function(){cancelTap();skipTap=true;});
        map.on("click",function(e){
            if(skipTap || !trimRange || !e.originalEvent || e.originalEvent.detail>1)return;
            cancelTap();
            // A second touch may turn this tap into a pinch or a double-tap zoom.
            tapTimer=setTimeout(function(){
                if(skipTap || !hostActive || browsing===false || document.hidden)return;
                var indices=trimCandidates(e.latlng);
                if(indices.length)location.href="/map/trim-pick?indices="+indices.map(function(i){return i.toFixed(7);}).join(",");
                else {
                    trimHint="请点在路线实线上";showMessage();
                    trimHintTimer=setTimeout(clearTrimHint,1600);
                }
            },330);
        });
    }
    function trimAt(index) {
        var run=Number.isFinite(index) && trimRuns.find(function(r){return index>=r.offset && index<=r.offset+r.path.length-1;});
        return run ? trimPoint(run.path,index-run.offset) : null;
    }
    function paintStop() {
        var stop=trimAt(trimStopIndex);
        if(stop){
            if(!startPin)startPin=marker(stop,true,true);
            else startPin.setLatLng(stop);
            if(trimFocus!==null){
                takeCamera();
                centerVisible(stop,Math.max(17,map.getZoom()));
            }
        } else if(startPin){map.removeLayer(startPin);startPin=null;}
        trimFocus=null;
    }
    function paintTrim() {
        trimFrame=null;
        if(!trimCount || !trimRange || !hostActive)return;
        // A waypoint edits a single marker. Never repaint the whole GPX on a mileage keystroke.
        if(trimStopPicker && trimBounds && trimBounds.isValid()){paintStop();return;}
        var max=trimCount-1, lo=Math.min(max,Math.max(0,trimRange[0])), hi=Math.min(max,Math.max(lo,trimRange[1]));
        var selected=[], a, b;
        trimBounds=L.latLngBounds([]);
        trimRuns.forEach(function(run){
            var start=Math.max(0,lo-run.offset), end=Math.min(run.path.length-1,hi-run.offset);
            if(end<start)return;
            var from=trimPoint(run.path,start), to=trimPoint(run.path,end);
            if(!a)a=from;
            b=to;
            var path=[from].concat(run.path.slice(Math.floor(start)+1,Math.ceil(end)),[to]);
            trimBounds.extend(L.latLngBounds(path));selected.push(path);
        });
        if(!a)return;
        trimHalo.setLatLngs(selected);trimLine.setLatLngs(selected);
        if(trimStopPicker){paintStop();return;}
        if(!startPin){startPin=marker(a,false);endPin=marker(b,true);}
        startPin.setLatLng(a);endPin.setLatLng(b);
        if(trimFocus!==null) {
            var target=trimAt(trimFocus);
            if(target) {
                takeCamera();
                centerVisible(target,Math.max(17,map.getZoom()));
            }
            trimFocus=null;
        } else if(trimFitRequested && fit()) trimFitRequested=false;
    }
    window.setTrimRange=function(from,to,fitSelection,focus,request,stopPicker) {
        cancelTap();
        if(trimStopPicker!==!!stopPicker){
            if(startPin){map.removeLayer(startPin);startPin=null;}
            if(endPin){map.removeLayer(endPin);endPin=null;}
            trimStopPicker=!!stopPicker;
            // Trimming opens a verified group of pause joins. A stop can be set on a whole
            // multi-part GPX, whose separate lines need not be connected at all.
            trimLinks.forEach(function(link){if(trimStopPicker)link.remove();else link.addTo(map);});
            trimBounds=null;trimFocus=null;trimFocusRequest=0;
        }
        trimStopIndex=focus;
        if(Number.isFinite(focus) && request && request!==trimFocusRequest) {
            trimFocusRequest=request;trimFocus=focus;
        }
        trimFitRequested=!!fitSelection && (!!trimRange || !userMoved);
        trimRange=[from,to];
        if(!trimFrame)trimFrame=requestAnimationFrame(paintTrim);
    };
    var hillPaths=[],hillRanges=[],hillBase=[],selectedHill=-1,hillOverlay=null;
    function paintHills(){
        if(hillOverlay){map.removeLayer(hillOverlay);hillOverlay=null;}
        var dark=query.get("theme")==="dark";
        hillBase.forEach(function(line){line.setStyle({color:dark?"#b6d0a9":"#3d6049"});});
        if(!hillRanges.length || !hillPaths.length)return;
        hillOverlay=L.layerGroup().addTo(map);
        var groups=hillRanges.map(function(){return [];});
        var distance=0,k=0;
        hillPaths.forEach(function(line){
            var local=[];
            for(var i=1;i<line.length && k<hillRanges.length;i++){
                var a=line[i-1],b=line[i],step=map.distance(a,b);
                if(step<=0)continue;
                var end=distance+step;
                while(k<hillRanges.length && hillRanges[k][1]<=distance)k++;
                for(var j=k;j<hillRanges.length && hillRanges[j][0]<end;j++){
                    var lo=Math.max(distance,hillRanges[j][0]),hi=Math.min(end,hillRanges[j][1]);
                    if(hi<=lo)continue;
                    function p(m){var f=(m-distance)/step;return [a[0]+(b[0]-a[0])*f,a[1]+(b[1]-a[1])*f];}
                    if(!local[j]){local[j]=[p(lo)];groups[j].push(local[j]);}
                    local[j].push(p(hi));
                }
                distance=end;
            }
        });
        groups.forEach(function(lines,index){
            if(!lines.length)return;
            var spec=hillRanges[index],on=index===selectedHill,paint=spec[2];
            var line=L.polyline(lines,{color:paint,opacity:on || selectedHill<0?1:.55,weight:on?7:5,interactive:false}).addTo(hillOverlay);
            var main=lines.reduce(function(a,b){return a.length>b.length?a:b;});
            var mid=main[Math.floor((main.length-1)/2)];
            L.marker(mid,{interactive:false,keyboard:false,icon:L.divIcon({className:"hill-number",
                html:'<span style="background:'+paint+'">'+(index+1)+'</span>',iconSize:[22,22],iconAnchor:[11,11]})}).addTo(hillOverlay);
            if(on){
                [lines[0][0],lines[lines.length-1][lines[lines.length-1].length-1]].forEach(function(point){
                    L.circleMarker(point,{radius:4,weight:2,color:"white",fillColor:paint,fillOpacity:1,interactive:false}).addTo(hillOverlay);
                });
                map.fitBounds(line.getBounds(),{paddingTopLeft:viewport.topLeft,paddingBottomRight:viewport.bottomRight,maxZoom:17,animate:false});
            }
        });
    }
    window.setTerrainClimbs=function(ranges,index){
        var was=selectedHill;
        hillRanges=Array.isArray(ranges)?ranges.filter(function(r){return Array.isArray(r) && isFinite(r[0]) && r[1]>r[0] && /^#[a-f0-9]{6}$/i.test(r[2]);}):[];
        selectedHill=index>=0 && index<hillRanges.length?index:-1;
        paintHills();
        if(was>=0 && selectedHill<0)fit();
    };
    var recordedOverview=false;
    function fitRecorded(){
        if(!recordedOverview || !initialized || !bounds.isValid() || viewport.hidden || !hostActive)return;
        followState(false);userMoved=true;
        if(camera)camera.fit();
        map.fitBounds(bounds,{paddingTopLeft:viewport.topLeft,paddingBottomRight:directLive?liveBottomPadding():viewport.bottomRight,maxZoom:17,animate:false});
        recordedOverview=false;
    }
    window.showRecordedOverview=function(){
        if(directLive)detachLive();
        if(live && browsing){recordedOverview=true;fitRecorded();}
    };
    function staticRoute(runs) {
        var points=0;
        var paths=displayPaths(runs,null);
        if(mode==="full")hillPaths=paths;
        paths.forEach(function(run) {
            points+=run.length;
            run.forEach(function(p){bounds.extend(p);});
            if(!first) first=run[0]; last=run[run.length-1];
            if(trim) {
                if(trimRuns.length) {
                    var previous=trimRuns[trimRuns.length-1].path;
                    var link=L.polyline([previous[previous.length-1],run[0]],{color:"#788681",weight:3,dashArray:"3 6",interactive:false});
                    trimLinks.push(link);
                    if(!trimStopPicker)link.addTo(map);
                }
                trimRuns.push({path:run,offset:trimCount});trimCount+=run.length;
                L.polyline(run,{color:query.get("theme")==="dark"?"#a2aba7":"#77837f",opacity:.68,weight:3,interactive:false}).addTo(map);
            } else if(run.length===1) L.circleMarker(run[0],{radius:3,color:"white",weight:2,fillColor:"#3d6049",fillOpacity:1}).addTo(map);
            else {
                var strokes=newLine(run);
                if(mode==="full")hillBase.push(strokes[1]);
            }
        });
        if(!last) { setLayer(false); routeError="这次骑行没有定位点"; showMessage(); return; }
        if(trim) {
            var night=query.get("theme")==="dark";
            trimHalo=L.polyline([],{color:night?"#18211f":"#ffffff",weight:9,interactive:false}).addTo(map);
            trimLine=L.polyline([],{color:night?"#91d7ac":"#306b50",weight:5,interactive:false}).addTo(map);
        }
        updateFitAvailable();
        if(!trim){startPin=marker(first,false); if(points>1)endPin=marker(last,true);}
        if (query.has("lat") && query.has("lon")) {
            var p=[Number(query.get("lat")),Number(query.get("lon"))];
            if(isFinite(p[0]) && isFinite(p[1])) {
                p[1]+=360*Math.round((bounds.getCenter().lng-p[1])/360);
                var supply=query.get("supply")==="true";
                L.circleMarker(p,{radius:8,weight:3,color:"white",fillColor:supply?"#ce582b":"#156aca",fillOpacity:1}).addTo(map)
                    .bindTooltip(supply?"补给点":"所选时刻",{permanent:true,direction:"top",offset:[0,-9]});
                pendingFocus=p;
            }
        }
        initialFit();
        if(hillRanges.length)paintHills();
        if(trim)paintTrim();
        setLayer(false);
        if(query.get("pauseLinks")==="true") requestJson("pause-links.json",function(links){
            // Only the approved joins are drawn. Leave hillPaths and replay distances untouched.
            var pairs=displayPaths(links,bounds.getCenter().lng).filter(function(pair){return pair.length===2;});
            if(pairs.length)newLine(pairs)[0].bringToBack();
        },function(){});
        if(replay) loadReplay();
        else if(preview && !trim)requestJson("replay.json",function(rows){if(rows.length)window.RoadReplay(map,rows,function(){},true)(Infinity,"speed");},function(){});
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
    var time=0, row=0, priorTime=0, priorRow=0, segment=null, strokes, tail=[], fetching=false, timer, lastUpdate=0, hostActive=true, liveReady=false;
    function startLiveLayer() {
        if(liveLayerReady || !packsReady)return;
        clearTimeout(liveLayerFallback);
        var initialPack=priority==="offline" && packForKey("pack-"+region);
        if(initialPack && !last && pendingInitialFit && !userMoved && follow && !camera.pointerCount() && !zooming)
            map.setView(packBounds(initialPack,map.getCenter().lng).getCenter(),
                Math.max(initialPack.min,Math.min(13,initialPack.max)),{animate:false});
        liveLayerReady=true;
        setLayer(false);
    }
    function scheduleLiveLayer() {
        if(liveLayerReady || !packsReady)return;
        clearTimeout(liveLayerFallback);
        if(!last){startLiveLayer();return;}
        // Give the real position one paint before MapLibre initializes WebGL.
        requestAnimationFrame(function(){requestAnimationFrame(startLiveLayer);});
    }
    window.setHostActive=function(value) {
        hostActive=!!value;
        landmarks.refresh();
        if(camera)camera.active(hostActive && !document.hidden);
        if(!hostActive || !scaleTimer)planScale();
        if(policy)policy.active(hostActive);
        if(!hostActive){clearTimeout(timer);cancelTap();}
        else {
            initialFit();
            if(trim)paintTrim();
            if(live && pendingRideCenter && follow)centerRider(directLive?rideZoom:Math.max(rideZoom,map.getZoom()));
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
               !isFinite(r[3]) || !isFinite(r[4]) || Math.abs(r[3])>90 || Math.abs(r[4])>180))){
                flush();strokes=null;tail=[];segment=null;priorRow=0;return;
            }
            if(r.length<5)return;
            var lng=r[4];
            if(last)lng+=360*Math.round((last[1]-lng)/360);
            var p=[r[3],lng];
            var cut=segment!==r[2] || time-priorTime>5000 || time<priorTime;
            if(camera)camera.fix(p,time,cut);
            // A pause join is for the stroke alone. Empty slots advance row but not priorRow.
            var join=segment!==r[2] && time>priorTime && priorRow>0 && r[5]===priorRow;
            if(cut && !join) { flush(); strokes=null;tail=[]; }
            if(!tail.length || last[0]!==p[0] || last[1]!==p[1]) {
                // Completed chunks retain their projected geometry while new fixes arrive.
                if(tail.length>=256) { flush();tail=[tail[tail.length-1]];strokes=null; }
                tail.push(p);changed=true;
            }
            if(!first)first=p;
            bounds.extend(p);last=p;priorTime=time;priorRow=row;segment=r[2];lastUpdate=Date.now();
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
            routeError="";
            trackChecked=true;
            locationHint=last ? "" : "正在等待本次骑行的定位";
            if(last) {
                pendingInitialFit=false;
                if(!initialized) {
                    if(courseBounds && Math.abs(courseBounds.getCenter().lng-last[1])>180)drawCourse(courseData,last[1]);
                    if(follow){camera.follow(true);centerRider(rideZoom);if(!scaleTimer)planScale();}
                    updateFitAvailable();
                    startPin=marker(first,false);
                    var rider=L.divIcon({className:"rider-dot",iconSize:[44,44],iconAnchor:[22,22],
                        html:'<span><svg viewBox="0 0 44 44" aria-hidden="true">'+
                            '<path d="M20 5Q22 1 24 5L38 35Q39.5 39.5 35 38L24 33Q22 32 20 33L9 38Q4.5 39.5 6 35Z"/>'+
                            '</svg></span>'});
                    endPin=L.marker(last,{interactive:false,zIndexOffset:1000,icon:rider}).addTo(map);
                    camera.mark();
                    initialized=true;
                    fitRecorded();
                } else if(batch.length) {
                    endPin.setLatLng(last);
                    var position=map.latLngToContainerPoint(last).subtract(map.getSize().divideBy(2)), size=camera.screenSize();
                    var tolerance=browsing?Math.min(size.x,size.y)*.16:1;
                    if(follow && !zooming && Math.hypot(position.x,position.y)>tolerance)centerRider(map.getZoom());
                }
                var fresh=time-priorTime<=5000 && Date.now()-lastUpdate<=5500;
                var dot=endPin.getElement();if(dot)dot.classList.toggle("stale",!fresh);
                if(batch.length || !fresh)landmarks.refresh();
                setLayer(false);
                if(!fresh)locationHint="显示最近一次定位";
            } else initialFit();
            scheduleLiveLayer();
            showMessage();
            if(hostActive && !document.hidden)timer=setTimeout(refresh,1800);
        },function(){
            fetching=false;routeError="暂时无法读取轨迹，正在重试";
            landmarks.refresh();
            startLiveLayer();showMessage();
            if(hostActive && !document.hidden)timer=setTimeout(refresh,3500);
        });
    }
    if(live) {
        // Match the native ride page from the very first frame, including
        // camera lead. Don't briefly show browser controls or resize the
        // surface on top of the first vector layer.
        if(useNativePicker && query.has("courseUp")) {
            window.setLiveMapState(false,false,false);
            var initialBearing=query.has("bearing")?Number(query.get("bearing")):null;
            camera.set(query.get("courseUp")==="true",query.get("moving")==="true",initialBearing,true);
        }
        liveReady=true;refresh();
        document.addEventListener("visibilitychange",function(){camera.active(!document.hidden && hostActive);planScale();if(!document.hidden && hostActive) refresh(); else clearTimeout(timer);});
    }
    loadTerrain();
    loadTerrainCoverage();
    function startWithPacks() {
        applyPreference();packsReady=true;
        if(mode==="area") {
            var p=packs.find(function(item){return item.id===query.get("pack");});
            if(!p){routeError="找不到这个离线地图包";showMessage();return;}
            var b=p.bounds;
            bounds.extend([b[1],b[0]]);bounds.extend([b[3],b[2]<b[0]?b[2]+360:b[2]]);
            updateFitAvailable();
            last=[b[1],b[0]];
            fit();setLayer(false);
            map.setMaxBounds(bounds.pad(.18));
            if(query.get("coursePreview")!=="true")
                map.setZoom(Math.min(p.max,map.getZoom()+.75),{animate:false});
        } else if(mode==="draw") {
            var startPack=packForKey(policy?"pack-"+region:preference) || packs[0];
            if(query.has("lat") && query.has("lon"))
                drawOrigin={point:[Number(query.get("lat")),Number(query.get("lon"))],zoom:16};
            else if(startPack)
                drawOrigin={point:packBounds(startPack,map.getCenter().lng).getCenter(),zoom:Math.min(15,startPack.max)};
            else drawOrigin={point:[30,110],zoom:4};
            if(!userMoved)centerVisible(drawOrigin.point,drawOrigin.zoom);
            updateFitAvailable();
            pendingInitialFit=false;
            setLayer(false);
        } else if(live) {
            if(trackChecked || routeError)scheduleLiveLayer();
            // A long ride can span many local batches. Keep the map usable
            // even if the track reader is slow or stops responding.
            else liveLayerFallback=setTimeout(startLiveLayer,750);
        } else if(terrainLibrary || mode==="terrain-select")setLayer(false);
        else loadRoute();
    }
    loadPacks(startWithPacks);
})();
