(function () {
    "use strict";
    // Each cell retains the provider that actually decoded. A package extent only
    // shortlists candidates: an MBTiles archive can have holes inside its bounds.
    window.RoadMapPolicy=function(map,io) {
        var priority,style,region,local,online,onlineKey,healthy=false,blocked=false,permanent=false;
        var active=true,generation=0,watchdog,retry,refresh,delay=30000,localCredit="",lastStatus={},lastQuickRetry=0;
        var disabledStyle=null,misses=new Map();
        function bounds(c) {
            return L.latLngBounds(map.unproject([c.x*256,(c.y+1)*256],c.z),map.unproject([(c.x+1)*256,c.y*256],c.z));
        }
        function available(c) {
            var b=bounds(c);
            return io.packs().filter(function(p) {
                return c.z>=p.min-2 && b.intersects(io.packBounds(p,b.getCenter().lng));
            }).sort(function(a,b){return Number(b.id===region)-Number(a.id===region);});
        }
        function visibleCell(c) {
            var view=io.visibleBounds(),b=bounds(c),shift=360*Math.round((view.getCenter().lng-b.getCenter().lng)/360);
            return view.intersects([[b.getSouth(),b.getWest()+shift],[b.getNorth(),b.getEast()+shift]]);
        }
        function defer() { if(!refresh && active)refresh=setTimeout(function(){refresh=null;sync();},30); }
        function cacheMiss(url) {
            if(misses.size>=256)misses.delete(misses.keys().next().value);
            misses.set(url,Date.now()+60000);
        }
        var full=[0,0,1,1];
        function part(c,b) {
            var a=map.project(b.getNorthWest(),c.z),d=map.project(b.getSouthEast(),c.z);
            var shift=Math.round((c.x+.5-(a.x+d.x)/512)/Math.pow(2,c.z))*Math.pow(2,c.z);
            return [a.x/256+shift-c.x,a.y/256-c.y,d.x/256+shift-c.x,d.y/256-c.y];
        }
        function overlap(a,b) {
            var r=[Math.max(a[0],b[0]),Math.max(a[1],b[1]),Math.min(a[2],b[2]),Math.min(a[3],b[3])];
            return r[2]-r[0]>1e-8 && r[3]-r[1]>1e-8?r:null;
        }
        function minus(a,r) {
            return [[a[0],a[1],r[0],a[3]],[r[2],a[1],a[2],a[3]],
                [r[0],a[1],r[2],r[1]],[r[0],r[3],r[2],a[3]]].filter(function(x){return x[2]-x[0]>1e-8 && x[3]-x[1]>1e-8;});
        }
        function paint(box,c,providers,tree,finished,alive) {
            if(providers.some(function(p){return c.z<p.min;})) {
                tree.children=[];var remaining=4;
                for(var j=0;j<4;j++){
                    var x=j%2,y=Math.floor(j/2),sub={z:c.z+1,x:c.x*2+x,y:c.y*2+y};
                    var child=L.DomUtil.create("div","",box),branch={c:sub};
                    child.style.cssText="position:absolute;overflow:hidden;width:50%;height:50%;left:"+(x*50)+"%;top:"+(y*50)+"%";
                    tree.children.push(branch);
                    var b=bounds(sub),eligible=providers.filter(function(p){return b.intersects(io.packBounds(p,b.getCenter().lng));});
                    paint(child,sub,eligible,branch,function(){if(--remaining===0)finished();},alive);
                }
                return;
            }
            tree.pieces=[];tree.uncovered=[full];tree.box=box;
            function attempt(i) {
                if(!alive())return;
                if(i>=providers.length || !tree.uncovered.length){tree.settled=true;finished();return;}
                var p=providers[i];
                var extent=part(c,io.packBounds(p,bounds(c).getCenter().lng));
                if(!tree.uncovered.some(function(r){return overlap(r,extent);})){attempt(i+1);return;}
                var z=p.mapsforge?c.z:Math.min(p.max,c.z),scale=Math.pow(2,c.z-z);
                var nx=Math.floor(c.x/scale),ny=Math.floor(c.y/scale);
                var url=L.Util.template(io.tileUrl(p),{z:z,x:nx,y:ny});
                if((misses.get(url)||0)>Date.now()){attempt(i+1);return;}
                var image=document.createElement("img");
                image.alt="";image.setAttribute("aria-hidden","true");
                image.style.cssText="position:absolute;max-width:none!important;max-height:none!important;width:"+scale*100+
                    "%;height:"+scale*100+"%;left:"+(-(c.x-nx*scale)*100)+"%;top:"+(-(c.y-ny*scale)*100)+"%";
                image.onload=function(){
                    if(!alive())return;
                    var rest=[];
                    tree.uncovered.forEach(function(r){
                        var piece=overlap(r,extent);
                        if(!piece){rest.push(r);return;}
                        var holder=L.DomUtil.create("div","",box);
                        holder.style.cssText="position:absolute;inset:0;clip-path:inset("+[piece[1],1-piece[2],1-piece[3],piece[0]].map(function(v){return v*100+"%";}).join(" ")+")";
                        holder.appendChild(image.parentNode?image.cloneNode():image);
                        tree.pieces.push({rect:piece,pack:p});rest.push.apply(rest,minus(r,piece));
                    });
                    tree.uncovered=rest;attempt(i+1);
                };
                image.onerror=function(){if(!alive())return;cacheMiss(url);attempt(i+1);};
                image.src=url;
            }
            attempt(0);
        }
        var tiles=L.GridLayer.extend({
            createTile:function(c,done) {
                var box=L.DomUtil.create("div","local-map-cell");
                box.style.overflow="hidden";
                var tree=box.coverage={c:c},self=this;
                // Leaflet registers the tile after createTile returns. An empty candidate list can finish synchronously.
                setTimeout(function(){
                    if(box.cancelled || !self._map)return;
                    paint(box,c,available(c),tree,function(){done(null,box);defer();},function(){return !box.cancelled && !!self._map;});
                },0);
                return box;
            }
        });
        function localOn(want) {
            if(want && !local) {
                local=new tiles({updateWhenIdle:true,keepBuffer:0,maxZoom:21,zIndex:3});
                local.on("tileunload",function(e){e.tile.cancelled=true;});
                local.on("load",defer);local.addTo(map);
            } else if(!want && local){map.removeLayer(local);local=null;}
        }
        function state() {
            var s={names:new Map(),labels:[],cover:[],supplement:new Map(),missing:false,pending:false,center:null,known:false},focus=io.focus(),seen=false;
            var preferOnline=priority==="online" && navigator.onLine!==false;
            var decoded=preferOnline?onlineTiles():[];
            function leaf(n) {
                if(!visibleCell(n.c))return;
                if(n.children){n.children.forEach(leaf);return;}
                seen=true;
                var coord=map.project(focus,n.c.z),world=Math.pow(2,n.c.z);
                var x=(coord.x/256%world+world)%world-n.c.x,y=coord.y/256-n.c.y,center=x>=0 && x<1 && y>=0 && y<1;
                var view=part(n.c,io.visibleBounds());
                var preferNet=preferOnline && onlineHas(bounds(n.c).getCenter(),decoded);
                if(n.box)n.box.style.visibility=preferNet?"hidden":"";
                if(!n.settled)s.pending=true;
                if(center && n.settled)s.known=true;
                (n.pieces||[]).forEach(function(piece){
                    var r=piece.rect;
                    if(!overlap(r,view))return;
                    if(!preferNet){
                        s.names.set(piece.pack.id,piece.pack);
                        // A local bitmap may already contain its own lettering, even without a POI index.
                        s.cover.push({c:n.c,rect:r});
                    }
                    // A cell can mix providers. Only name features on the visible part of this actual tile.
                    if(!preferNet && piece.pack.mapsforge && n.c.z>=14)
                        s.labels.push({id:piece.pack.id,c:n.c,rect:r});
                    if(center && x>=r[0] && x<r[2] && y>=r[1] && y<r[3])s.center=piece.pack;
                });
                if(n.settled && n.uncovered.some(function(r){return overlap(r,view);}))s.missing=true;
            }
            if(local)Object.keys(local._tiles).forEach(function(k){var t=local._tiles[k];if(t.current && t.el.coverage)leaf(t.el.coverage);});
            if(!seen)s.pending=true;
            return s;
        }
        function dropOnline() {
            generation++;clearTimeout(watchdog);
            if(online){online.off("loading",loading).off("load",loaded);map.removeLayer(online);}
            online=null;onlineKey=null;healthy=false;
        }
        function onlineTiles(){
            if(!online)return [];
            if(onlineKey!=="vector")return Object.values(online._tiles||{}).filter(function(t){
                return t.current && t.el.naturalWidth>0;
            }).map(function(t){return t.coords;});
            var gl=online.getMaplibreMap(),cache=gl && gl.style && gl.style.sourceCaches && gl.style.sourceCaches.openmaptiles;
            return cache?Object.values(cache._tiles).filter(vectorDecoded).map(function(t){return t.tileID.canonical;}):[];
        }
        // MapLibre 4.x also sets "loaded" for an HTTP 404 with no PBF.
        function vectorDecoded(t){return t.state==="loaded" && !!(t.latestRawTileData && t.latestRawTileData.byteLength);}
        function onlineHas(point,decoded) {
            function containsPoint(c) {
                var p=map.project(point,c.z),n=Math.pow(2,c.z);
                return (Math.floor(p.x/256)%n+n)%n===(c.x%n+n)%n && Math.floor(p.y/256)===c.y;
            }
            var level=-1;
            (decoded || onlineTiles()).forEach(function(c){if(c.z>level && containsPoint(c))level=c.z;});
            if(level<0 || onlineKey!=="vector")return level>=0;
            var gl=online.getMaplibreMap(),cache=gl && gl.style && gl.style.sourceCaches && gl.style.sourceCaches.openmaptiles;
            // A cached parent tile cannot vouch for an errored child at the displayed resolution.
            return !cache || !Object.values(cache._tiles).some(function(t){
                var c=t.tileID.canonical;
                return c.z>level && (t.state==="errored" || t.state==="loaded" && !vectorDecoded(t)) && containsPoint(c);
            });
        }
        function tryAgain() {
            blocked=false;permanent=false;
            if(online && onlineKey==="vector"){
                var gl=online.getMaplibreMap(),caches=gl && gl.style && gl.style.sourceCaches;
                var roads=caches && caches.openmaptiles;
                if(roads && roads.getSource().loaded()){
                    Object.values(caches).forEach(function(cache){
                        Object.keys(cache._tiles).forEach(function(key){
                            var tile=cache._tiles[key];
                            // "reloading" only reparses the worker's old PBF. An expired tile fetches its URL again.
                            if(tile.state==="errored" || cache===roads && tile.state==="loaded" && !vectorDecoded(tile))
                                cache._reloadTile(key,"expired");
                        });
                    });
                    gl.triggerRepaint();loading();
                } else dropOnline();
            } else if(online){
                Object.keys(online._tiles).forEach(function(key){if(!online._tiles[key].el.naturalWidth)online._removeTile(key);});
                loading();online._update();
            }
            sync();
        }
        function scheduleRetry() {
            clearTimeout(retry);
            if(!permanent && active && !document.hidden && navigator.onLine!==false) {
                retry=setTimeout(tryAgain,delay);
                delay=Math.min(180000,delay*2);
            }
        }
        function bad(unavailable) {
            if(blocked || !online && !unavailable)return;
            clearTimeout(watchdog);healthy=false;
            blocked=true;permanent=!!unavailable;scheduleRetry();defer();
        }
        function loading() {
            if(blocked || !active || navigator.onLine===false)return;
            clearTimeout(watchdog);
            var run=generation;
            watchdog=setTimeout(function(){if(run===generation)bad(false);},8000);
        }
        function good() {
            if(blocked || navigator.onLine===false)return;
            clearTimeout(watchdog);healthy=true;delay=30000;defer();
        }
        function loaded() {
            if(blocked || !online || !online._tiles)return;
            var visible=Object.values(online._tiles).filter(function(t){return t.current && visibleCell(t.coords);});
            if(visible.some(function(t){return !t.el.naturalWidth;}))bad(false);
            else if(visible.length)good();
        }
        function onlineOn(want) {
            var key=style==="vector" && disabledStyle==="vector"?"street":style;
            if(online && (onlineKey!==key || !want && !((blocked || navigator.onLine===false) && onlineTiles().some(visibleCell))))dropOnline();
            if(!want || online || blocked)return;
            var entry=io.layers[key];
            if(!entry && key==="vector"){disabledStyle="vector";onlineOn(true);return;}
            if(!entry){bad(true);return;}
            online=entry.layer;onlineKey=key;var run=++generation;
            // One attribution line owns all visible providers, including identical credits
            // from an online map and an imported copy of the same map data.
            online.getAttribution=function(){return "";};
            function vectorUnavailable(){dropOnline();disabledStyle="vector";onlineOn(true);defer();}
            try {
                if(key!=="vector"){
                    if(!online.policyTile){
                        online.policyTile=online.createTile;
                        online.createTile=function(c,done){
                            if(!blocked && navigator.onLine!==false)return this.policyTile(c,done);
                            var empty=new Image();setTimeout(function(){done(new Error("offline"),empty);},0);return empty;
                        };
                    }
                    online.off("tileload",defer).on("tileload",defer).on("loading",loading).on("load",loaded);
                } else online.options.transformRequest=function(url){
                    return {url:(blocked || navigator.onLine===false) && /^https:\/\//.test(url) &&
                        new URL(url).origin!==location.origin ? location.origin+"/map/unavailable-tile":url};
                };
                loading();online.addTo(map);
                if(key==="vector"){
                    var gl=online.getMaplibreMap();
                    gl.on("error",function(e){
                        if(run!==generation)return;
                        // Missing glyphs/sprites need not mean the road tiles failed.
                        if(e.sourceId || !gl.isStyleLoaded())loadingIfNeeded();
                    });
                    gl.on("idle",function(){
                        if(run!==generation || !gl.isStyleLoaded() || !gl.areTilesLoaded())return;
                        // The bundled MapLibre marks an errored tile as settled in areTilesLoaded().
                        // Check visible road tiles themselves before retiring the local fallback.
                        var cache=gl.style && gl.style.sourceCaches && gl.style.sourceCaches.openmaptiles;
                        var road=cache && Object.values(cache._tiles).filter(function(t){return visibleCell(t.tileID.canonical);});
                        if(road && road.some(function(t){return t.state==="errored" || t.state==="loaded" && !vectorDecoded(t);}))bad(false);
                        else if(road && road.some(vectorDecoded))good();
                    });
                    gl.on("sourcedataloading",function(e){if(run===generation && e.dataType==="source")loadingIfNeeded();});
                    gl.on("sourcedata",function(e){if(run===generation && e.tile)defer();});
                    function loadingIfNeeded(){ if(!healthy)return;healthy=false;loading(); }
                }
            } catch(e){if(key==="vector")vectorUnavailable();else bad(true);}
        }
        // When the online map fills the screen, supplement it from installed
        // Mapsforge data without starting a second bitmap renderer underneath.
        function supplement(s) {
            var z=Math.round(map.getZoom()),view=io.visibleBounds(),world=Math.pow(2,z);
            if(!io.packs().some(function(p){
                return p.mapsforge && z>=p.min && io.packBounds(p,view.getCenter().lng).intersects(view);
            }))return;
            var start=map.project(view.getNorthWest(),z),end=map.project(view.getSouthEast(),z);
            for(var y=Math.max(0,Math.floor(start.y/256));y<=Math.min(world-1,Math.floor(end.y/256));y++){
                for(var x=Math.floor(start.x/256);x<=Math.floor(end.x/256);x++){
                    var c={z:z,x:(x%world+world)%world,y:y};
                    // Adjacent regions can share a tile. Use the same preferred-region
                    // ordering as the offline renderer, down to the part inside each pack.
                    var rest=[full];
                    available(c).forEach(function(pack){
                        if(!pack.mapsforge || z<pack.min || !rest.length)return;
                        var extent=part(c,io.packBounds(pack,bounds(c).getCenter().lng)),next=[];
                        rest.forEach(function(r){
                            var piece=overlap(r,extent);
                            if(!piece){next.push(r);return;}
                            s.labels.push({id:pack.id,c:c,rect:piece});
                            s.supplement.set(pack.id,pack);
                            next.push.apply(next,minus(r,piece));
                        });
                        rest=next;
                    });
                }
            }
        }
        function report(s) {
            var localPacks=Array.from(s.names.values()),net=online && onlineHas(io.focus()) && onlineKey,pack=s.center;
            var preferOnline=priority==="online" && navigator.onLine!==false;
            var actual=net && preferOnline?net:pack?"pack-"+pack.id:net || null;
            var localNames=localPacks.concat(Array.from(s.supplement.values())).map(function(p){return p.credit || p.name;});
            var summary=Array.from(new Set(localNames.concat(onlineKey?[io.layers[onlineKey].shortCredit]:[])
                .reduce(function(tokens,line){return tokens.concat(line.split(/\s+·\s+/));},[]))).join(" · ");
            var link=summary?'<a href="#credits" class="credit">'+io.escape(summary)+'</a>':"";
            if(link!==localCredit){
                if(localCredit)map.attributionControl.removeAttribution(localCredit);
                if(link)map.attributionControl.addAttribution(link);
                localCredit=link;
            }
            var noNetwork=navigator.onLine===false;
            var missing=!s.pending && (s.missing || !s.center);
            var status=missing && (noNetwork || blocked) ?
                (noNetwork?"当前无网络":"在线底图暂不可用")+(localPacks.length?"，部分区域缺少离线地图":"，地图可能不完整"):"";
            var mixed=localPacks.length>1 || !!(localPacks.length && (s.missing || preferOnline) && onlineTiles().some(visibleCell));
            var title=actual && actual.indexOf("pack-")===0?pack.name:net?io.layers[net].title:(s.pending && !noNetwork && !blocked ? "正在加载底图" : "底图");
            if(mixed)title+=" · 混合";
            lastStatus={actual:actual,pack:pack && pack.id,known:s.known,mixed:mixed};
            var details=localNames.concat(onlineKey?[io.layers[onlineKey].credit]:[]);
            if(localPacks.some(function(p){return p.id==="f8583ab82fe9b888bb92fb991a3d9d3f02b96dc175e5386418f1d4eb8d0a8c43";}))
                details.push("西湖地图由踏风团队制图，图像许可 CC BY 4.0，源数据许可 ODbL 1.0。");
            if(onlineKey==="cycle")details.push("瓦片托管：OpenStreetMap France");
            if(onlineKey==="cycle" || onlineKey==="street")details.push("数据许可 ODbL 1.0");
            io.report(title,status,Array.from(new Set(details)).join(" · "),actual);
        }
        function sync() {
            if(!priority || !active || document.hidden)return;
            var connected=navigator.onLine!==false;
            var wantLocal=priority==="offline" || !connected || blocked || !!local && !healthy;
            localOn(wantLocal);
            var s=state();
            onlineOn(connected && !blocked && (priority==="online" || s.missing || s.pending && !!online || !io.packs().length));
            if(io.labels){
                var gl=onlineKey==="vector" && map.getZoom()>=13.5 ? online.getMaplibreMap() : null;
                if(gl && !local && io.packs().length && onlineTiles().some(visibleCell))supplement(s);
                io.labels(s.labels,gl,s.cover,s.supplement.size>0);
            }
            report(s);
        }
        this.apply=function(nextPriority,nextStyle,nextRegion,reset) {
            var changed=priority!==nextPriority || style!==nextStyle || region!==nextRegion;
            if(reset && !changed) {
                clearTimeout(retry);delay=30000;
                if(misses.size){misses.clear();localOn(false);}
                if(navigator.onLine!==false){tryAgain();return;}
            }
            if(changed){
                if(style!==nextStyle)disabledStyle=null;
                priority=nextPriority;style=nextStyle;region=nextRegion;
                clearTimeout(retry);blocked=false;permanent=false;delay=30000;
                dropOnline();localOn(false);misses.clear();
            }
            sync();
        };
        this.inspect=function(done){
            if(lastStatus.known){done(lastStatus);return;}
            var point=io.focus(),z=Math.max(0,Math.min(21,Math.round(map.getZoom()))),approx=map.project(point,z);
            var world=Math.pow(2,z),x=((Math.floor(approx.x/256)%world)+world)%world;
            var candidates=available({z:z,x:x,y:Math.floor(approx.y/256)}).filter(function(p){return io.contains(p,point[0],point[1]);});
            var used=false,limit=setTimeout(function(){finish(null,false);},700);
            function finish(p,known){
                if(used)return;
                used=true;clearTimeout(limit);done(Object.assign({},lastStatus,{pack:p && p.id,known:known}));
            }
            function check(i){
                if(used)return;
                if(i>=candidates.length){finish(null,true);return;}
                var p=candidates[i],native=Math.min(p.mapsforge?21:p.max,Math.max(p.min,z)),q=map.project(point,native);
                var n=Math.pow(2,native),url=L.Util.template(io.tileUrl(p),{z:native,x:(Math.floor(q.x/256)%n+n)%n,y:Math.floor(q.y/256)});
                if((misses.get(url)||0)>Date.now()){check(i+1);return;}
                var img=new Image();img.onload=function(){finish(p,true);};img.onerror=function(){cacheMiss(url);check(i+1);};img.src=url;
            }
            check(0);
        };
        this.refreshLocal=function(){misses.clear();localOn(false);sync();};
        map.on("headingend",defer);
        this.active=function(value){active=value;if(!value){clearTimeout(retry);clearTimeout(watchdog);}else {if(blocked)scheduleRetry();else if(online && !healthy)loading();sync();}};
        function network(){
            clearTimeout(retry);delay=30000;
            if(navigator.onLine===false){clearTimeout(watchdog);blocked=true;healthy=false;sync();}
            else if(blocked && active && !document.hidden)retry=setTimeout(function(){lastQuickRetry=Date.now();tryAgain();},
                Math.max(800,10000-(Date.now()-lastQuickRetry)));
            else sync();
        }
        window.addEventListener("online",network);window.addEventListener("offline",network);
        document.addEventListener("visibilitychange",function(){if(document.hidden){clearTimeout(watchdog);clearTimeout(retry);}
            else if(active){if(blocked)scheduleRetry();else if(online && !healthy)loading();sync();}});
    };
})();
