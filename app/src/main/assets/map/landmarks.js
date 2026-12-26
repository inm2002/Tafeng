// Names come from the exact Mapsforge tiles already drawn by the Android reader.
// Keep them separate from the bitmap so they remain upright as the camera turns.
window.offlineLandmarks=function(map,camera,read,viewState) {
    "use strict";
    var pane=map.createPane("landmarks"), cache=new Map(), cells=[], busy=false, next=0, generation=0;
    pane.classList.add("leaflet-zoom-hide");
    var measure=document.createElement("canvas").getContext("2d");
    var icons={
        park:"M0 -5L-3 0H-1.6L-4 2.8H4L1.6 0H3ZM0 3V4.7",
        school:"M-5 -1.4L0 -4L5 -1.4L0 1ZM-3 0V2Q0 4.5 3 2V0M5 -1V2",
        building:"M-3 4V-4H3V4M-4 4H4M-1 -2H1M-1 0H1M0 2V4",
        sight:"M-4.5 -1.7L0 -4.3L4.5 -1.7ZM-3 0V2M0 0V2M3 0V2M-4 4H4",
        health:"M-1.3 -4H1.3V-1.3H4V1.3H1.3V4H-1.3V1.3H-4V-1.3H-1.3Z",
        station:"M-3.5 -4H3.5V2H-3.5ZM-3.5 -1H3.5M-1.7 2L-3.5 4M1.7 2L3.5 4",
        bike:"M-3 -1a2 2 0 1 0 .01 0M3 -1a2 2 0 1 0 .01 0M-3 1L-1 -2L1 1L3 -2H1",
        shop:"M-4 4V-1H4V4ZM-5 -1L-3.5 -4H3.5L5 -1M0 4V1"
    };
    function label(item,offset,large) {
        var marker=L.DomUtil.create("div","map-landmark");
        L.DomUtil.setPosition(marker,item.anchor);
        var body=L.DomUtil.create("div","landmark-body "+item.kind+(large?" large":""),marker);
        var line=L.DomUtil.create("span","landmark-line",body);
        line.style.transform="translate("+offset.x+"px,"+offset.y+"px)";
        if(offset.reverse)line.style.flexDirection="row-reverse";
        var ns="http://www.w3.org/2000/svg",svg=document.createElementNS(ns,"svg");
        svg.setAttribute("viewBox","-8 -8 16 16");
        svg.setAttribute("aria-hidden","true");
        var path=document.createElementNS(ns,"path");
        path.setAttribute("d",icons[item.kind]);svg.appendChild(path);
        line.appendChild(svg);
        line.appendChild(document.createTextNode(item.name));
        return marker;
    }
    function position(latlng) {
        var point=map.latLngToContainerPoint(latlng);
        return camera?camera.toScreen(point):point;
    }
    function draw() {
        var state=viewState(),zoom=map.getZoom();
        if(!state.active || zoom<13.5 || !cells.length){pane.textContent="";return;}
        var size=camera?camera.screenSize():map.getSize(),w=size.x,h=camera?size.y:(state.height||size.y);
        var following=state.following,large=following && !state.compact,items=[],blocked=[],names=new Set();
        var cap=state.compact?3:Math.min(following?5:12,Math.max(2,Math.round(w*h/(following?53000:24000))));
        var gap=following?15:7,near=map.getCenter().lng;
        cells.forEach(function(cell){
            var list=cache.get(cell.key);
            if(!list)return;
            list.forEach(function(row){
                if(!icons[row[3]] || !row[2])return;
                var geo=L.latLng(row[0],row[1]+360*Math.round((near-row[1])/360)),p=position(geo);
                if(p.x<14 || p.x>w-14 || p.y<14 || p.y>h-26)return;
                if(cell.rect){
                    var c=cell.c,r=cell.rect,t=map.project([row[0],row[1]],c.z);
                    var x=t.x/256-c.x,y=t.y/256-c.y;
                    if(x<r[0] || x>=r[2] || y<r[1] || y>=r[3])return;
                }
                items.push({name:row[2],kind:row[3],rank:row[4],x:p.x,y:p.y,anchor:map.latLngToLayerPoint(geo)});
            });
        });
        if(!items.length){pane.textContent="";return;}
        // Prefer recognisable landmarks; when an area is sparse a named building is useful, too.
        items.sort(function(a,b){return b.rank-a.rank || a.y-b.y || a.x-b.x;});
        // The route editor's crosshair and native guidance cards aren't Leaflet markers.
        if(state.mode==="draw")blocked.push([w/2-10,h/2-10,w/2+10,h/2+10]);
        if(state.mode==="trim")blocked.push([0,0,Math.min(w-70,195),65]);
        if(state.guidance){
            var inset=state.guidance.topLeft;
            blocked.push(w>h?[0,0,inset[0],h]:[0,0,w,inset[1]]);
            blocked.push([0,h-state.guidance.bottomRight[1],w,h]);
        }
        map.eachLayer(function(layer){
            if(!(layer instanceof L.Marker || layer instanceof L.CircleMarker))return;
            var p=position(layer.getLatLng()),radius=following?32:20;
            blocked.push([p.x-radius,p.y-radius,p.x+radius,p.y+radius]);
        });
        document.querySelectorAll("#tools,#fit,#follow,#source,#mapNorth,#legend").forEach(function(el){
            var r=el.getBoundingClientRect();
            if(r.width && r.height)blocked.push([r.left,r.top,r.right,r.bottom]);
        });
        var fragment=document.createDocumentFragment(),anchors=[];
        measure.font="600 "+(large?14:13)+"px Roboto, sans-serif";
        for(var i=0;i<items.length && names.size<cap;i++){
            var item=items[i];
            if(names.has(item.name) || anchors.some(function(a){
                return Math.hypot(a.x-item.x,a.y-item.y)<(following?80:40);
            }))continue;
            var width=Math.ceil(measure.measureText(item.name).width)+24;
            var options=[{x:-8,y:-10},{x:8-width,y:-10,reverse:true}];
            // Keep the central road free when a label fits on the outside.
            if(item.x<w/2)options.reverse();
            if(state.mode==="draw" && Math.abs(item.y-h/2)<28 && Math.abs(item.x-w/2)<width){
                var above=item.y<h/2;
                options.push({x:-width/2,y:above?-41:21});
            }
            for(var j=0;j<options.length;j++){
                var offset=options[j],left=item.x+offset.x,top=item.y+offset.y;
                if(left<5 || left+width>w-5 || top<4 || top+20>h-18)continue;
                if(blocked.some(function(r){
                    return left+width+gap>r[0] && left-gap<r[2] && top+20+gap>r[1] && top-gap<r[3];
                }))continue;
                blocked.push([left,top,left+width,top+20]);
                anchors.push(item);names.add(item.name);
                fragment.appendChild(label(item,offset,large));break;
            }
        }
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
            keys.forEach(function(k){cache.set(k,data && Array.isArray(data[k])?data[k]:[]);});
            refresh();
        }
        read("landmarks.json?tiles="+encodeURIComponent(keys.join(",")),finish,function(){finish(null);});
    }
    function setCells(visible){
        cells=visible;
        var keys=new Set();
        cells.forEach(function(t){
            t.key=[t.id,t.c.z,t.c.x,t.c.y].join("/");keys.add(t.key);
        });
        cache.forEach(function(_,key){if(!keys.has(key))cache.delete(key);});
        if(!cells.length && !pane.firstChild)return;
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
        generation++;busy=false;cache.clear();setCells([]);
    }
    return {setCells:setCells,watchArea:watchArea,refresh:refresh,invalidate:invalidate};
};
