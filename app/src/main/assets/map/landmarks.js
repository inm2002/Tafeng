// One layout for online and offline landmarks keeps labels upright as the camera turns.
window.mapLandmarks=function(map,camera,read,viewState) {
    "use strict";
    var pane=map.createPane("landmarks"), cache=new Map(), cells=[], busy=false, next=0, generation=0;
    var vector=window.vectorLandmarks(camera),online=[],cover=[],overlay=false;
    pane.classList.add("leaflet-zoom-hide");
    var layout=window.landmarkLayout(),icons=window.landmarkIcons;
    var streets=camera?window.rideRoadLabels(map,camera):null;
    function label(item,offset,style,large) {
        var marker=L.DomUtil.create("div","map-landmark");
        L.DomUtil.setPosition(marker,item.anchor);
        var body=L.DomUtil.create("div","landmark-body "+item.kind+" tier-"+style.tier+" "+offset.mode+(large?" large":""),marker);
        body.style.setProperty("--icon-size",style.icon+"px");
        body.style.setProperty("--name-gap",style.gap+"px");
        body.style.setProperty("--name-size",style.size+"px");
        body.style.setProperty("--name-weight",style.weight);
        var line=L.DomUtil.create("span","landmark-line",body);
        line.style.transform="translate("+offset.dx+"px,"+offset.dy+"px)";
        if(offset.mode==="left")line.style.flexDirection="row-reverse";
        if(offset.mode!=="text-only"){
            var ns="http://www.w3.org/2000/svg",svg=document.createElementNS(ns,"svg");
            svg.setAttribute("viewBox","-8 -8 16 16");
            svg.setAttribute("aria-hidden","true");
            var path=document.createElementNS(ns,"path");
            path.setAttribute("d",icons[item.kind]);svg.appendChild(path);line.appendChild(svg);
        }
        if(offset.mode==="icon-only")body.setAttribute("aria-label",item.name);
        else L.DomUtil.create("span","landmark-text",line).textContent=item.name;
        return marker;
    }
    function toScreen(p){return camera?camera.toScreen(p):p;}
    function position(latlng){return toScreen(map.latLngToContainerPoint(latlng));}
    function inside(row,cell){
        var c=cell.c,r=cell.rect,t=map.project([row[0],row[1]],c.z);
        var x=t.x/256-c.x,y=t.y/256-c.y;
        return x>=r[0] && x<r[2] && y>=r[1] && y<r[3];
    }
    function printedLabels(cell,boxes,captions){
        if(!boxes.length)return;
        var c=cell.c,scale=map.getZoomScale(map.getZoom(),c.z);
        var origin=map.unproject([c.x*256,c.y*256],c.z);
        origin.lng+=360*Math.round((map.getCenter().lng-origin.lng)/360);
        var start=map.latLngToContainerPoint(origin);
        function screen(x,y){return toScreen(start.add([x*scale,y*scale]));}
        boxes.forEach(function(r){
            var clip=cell.rect;
            if(clip && (r[2]<=clip[0]*256 || r[0]>=clip[2]*256 || r[3]<=clip[1]*256 || r[1]>=clip[3]*256))return;
            var b=L.bounds([screen(r[0],r[1]),screen(r[2],r[3]),screen(r[0],r[3]),screen(r[2],r[1])]);
            captions.push([b.min.x,b.min.y,b.max.x,b.max.y]);
        });
    }
    // Leaflet has already simplified and clipped each track. Only the outer
    // stroke is needed here, including on a ride with hours of recorded points.
    function routeSegments(layer,lines){
        if(!(layer instanceof L.Polyline) || layer instanceof L.Polygon || layer.options.weight<7)return;
        var course=layer.options.renderer && layer.options.renderer.options.pane==="courseLines";
        if(course && camera && layer.options.weight<12)return;
        (layer._parts||[]).forEach(function(part){
            var prev;
            part.forEach(function(p){
                var pt=toScreen(map.layerPointToContainerPoint(p));
                if(prev)lines.push([prev,pt,course]);
                prev=pt;
            });
        });
    }
    function draw() {
        var state=viewState(),zoom=map.getZoom();
        if(!state.active || zoom<13.5 || !cells.length && !online.length && !vector.roads().length){
            if(streets)streets.hide();
            pane.textContent="";return;
        }
        var size=camera?camera.screenSize():map.getSize(),w=size.x,h=camera?size.y:(state.height||size.y);
        var following=state.following,items=[],blocked=[],captions=[],lines=[],near=map.getCenter().lng;
        var restricted=[],roads=[];
        function candidate(row,cell){
            if(!Object.prototype.hasOwnProperty.call(icons,row[3]) || !row[2] || row[5]>Math.round(zoom))return;
            var geo=L.latLng(row[0],row[1]+360*Math.round((near-row[1])/360)),p=position(geo);
            if(p.x<10 || p.x>w-10 || p.y<12 || p.y>h-20)return;
            if(cell && cell.rect && !inside(row,cell))return;
            if(!cell && cover.some(function(part){return inside(row,part);}))return;
            items.push({name:row[2],kind:row[3],rank:row[4],order:row[6]||0,vector:!cell || overlay,
                key:row.slice(0,4).join("/"),lat:row[0],lon:row[1],point:geo,
                x:p.x,y:p.y,anchor:map.latLngToLayerPoint(geo)});
        }
        cells.forEach(function(cell){
            var data=cache.get(cell.key);
            if(!data)return;
            if(streets && data.roads)data.roads.forEach(function(road){roads.push(road);});
            if(data.restricted)data.restricted.forEach(function(r){restricted.push(r);});
            data.points.forEach(function(row){candidate(row,cell);});
            printedLabels(cell,data.boxes,captions);
        });
        online.forEach(function(row){candidate(row,null);});
        // Even adjacent tiles may contain a rounded copy without access tags.
        // Match the physical facility, not every toilet on the same street.
        if(restricted.length)items=items.filter(function(item){
            return !restricted.some(function(r){
                return item.kind===r[2] && item.point.distanceTo([r[0],r[1]])<=3;
            });
        });
        if(!items.length && !streets){pane.textContent="";return;}
        // The route editor's crosshair and native guidance cards aren't Leaflet markers.
        if(state.mode==="draw")blocked.push([w/2-10,h/2-10,w/2+10,h/2+10]);
        if(state.mode==="trim")blocked.push([0,0,Math.min(w-70,195),65]);
        map.eachLayer(function(layer){
            routeSegments(layer,lines);
            if(!(layer instanceof L.Marker || layer instanceof L.CircleMarker))return;
            var p=position(layer.getLatLng()),radius=following?32:20;
            blocked.push([p.x-radius,p.y-radius,p.x+radius,p.y+radius]);
        });
        document.querySelectorAll("#tools,#fit,#follow,#source,#mapNorth,#legend,#message,.leaflet-control-scale").forEach(function(el){
            var r=el.getBoundingClientRect();
            if(r.width && r.height)blocked.push([r.left,r.top,r.right,r.bottom]);
        });
        var fragment=document.createDocumentFragment();
        if(streets){
            var network=vector.roads();
            if(cover.length)network=network.filter(function(road){
                var pts=road[3];
                for(var i=0;i<pts.length;i+=2){
                    if(!cover.some(function(c){return inside([pts[i],pts[i+1]],c);}))return true;
                }
                return false;
            });
            streets.paint(network.concat(roads),state,size,blocked,captions,lines,fragment);
        }
        layout(items,{w:w,h:h,zoom:zoom,following:following,mode:state.mode,compact:state.compact},
            blocked,captions,lines,vector.occupied,function(item,offset,metric,large){
                fragment.appendChild(label(item,offset,metric,large));
            });
        pane.textContent="";pane.appendChild(fragment);
    }
    function refresh(){
        // Area previews may finish loading tiles while the WebView is paused.
        if(!next)next=requestAnimationFrame(function(){next=0;load();draw();});
    }
    function load(){
        if(busy || !cells.length || !viewState().active)return;
        var keys=Array.from(new Set(cells.map(function(c){return c.key;})))
            .filter(function(k){return !cache.has(k);}).slice(0,32);
        if(!keys.length)return;
        busy=true;
        var requested=generation;
        function finish(data){
            if(requested!==generation)return;
            busy=false;
            keys.forEach(function(k){cache.set(k,data && data[k] || null);});
            refresh();
        }
        read("landmarks.json?tiles="+encodeURIComponent(keys.join(","))+(overlay?"&overlay=1":"")+
            (streets?"&rideNames=1":""),finish,function(){finish(null);});
    }
    function setCells(visible,gl,occluded,supplement){
        if(overlay!==!!supplement){
            generation++;busy=false;cache.clear();overlay=!!supplement;
        }
        online=vector.read(gl);
        cover=occluded||[];
        cells=visible;
        var keys=new Set();
        cells.forEach(function(t){
            t.key=[t.id,t.c.z,t.c.x,t.c.y].join("/");keys.add(t.key);
        });
        cache.forEach(function(_,key){if(!keys.has(key))cache.delete(key);});
        if(!streets && !cells.length && !online.length && !pane.firstChild)return;
        refresh();
    }
    // The downloaded-region preview uses a single Leaflet layer, without mixed-provider policy.
    function watchArea(layer,id){
        function update(){
            if(!map.hasLayer(layer))return;
            var visible=[];
            Object.keys(layer._tiles).forEach(function(k){
                var t=layer._tiles[k];
                if(t.current && t.el.naturalWidth && t.coords.z>=14)
                    visible.push({id:id,c:layer._wrapCoords(t.coords)});
            });
            setCells(visible);
        }
        layer.on("load",update);
        layer.on("remove",function(){setCells([]);});
        map.on("moveend",update);
    }
    // Installing a place index can change the labels but leave the road tile IDs unchanged.
    function invalidate(){
        generation++;busy=false;cache.clear();overlay=false;setCells([]);
    }
    return {setCells:setCells,watchArea:watchArea,refresh:refresh,invalidate:invalidate};
};
