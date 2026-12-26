// Street names on the live map use the same collision space as the guidance,
// track and places. Other map screens keep the cartography of their base style.
window.rideRoadLabels=function(map,camera){
    "use strict";
    var badge=L.DomUtil.create("div","ride-road-name",document.body);
    badge.hidden=true;
    var previous="",measure=document.createElement("canvas").getContext("2d");
    function hide(){badge.hidden=true;previous="";}
    function overlap(a,b,gap){
        return a[0]<b[2]+gap && a[2]+gap>b[0] && a[1]<b[3]+gap && a[3]+gap>b[1];
    }
    function touches(box,lines){
        var bounds=L.bounds([box[0]-8,box[1]-8],[box[2]+8,box[3]+8]);
        return lines.some(function(s){return !!L.LineUtil.clipSegment(s[0],s[1],bounds);});
    }
    function showCurrent(roads,state,w,h,blocked,lines){
        if(!state.fix || !state.following || !state.guidance){hide();return;}
        var name=window.rideRoadGeometry.current(roads,state.fix,camera.bearing(),previous);
        previous=name;
        if(!name){badge.hidden=true;return;}
        var wide=w>h,left=wide?state.guidance.topLeft[0]+14:16,right=wide?w-74:w-16;
        var credit=document.querySelector(".leaflet-control-attribution");
        var bottom=Math.max(33,credit?credit.offsetHeight+8:0);
        if(right-left<82 || h<230){badge.hidden=true;return;}
        badge.hidden=false;
        if(badge.textContent!==name)badge.textContent=name;
        badge.style.maxWidth=Math.min(right-left,250)+"px";
        badge.style.bottom=bottom+"px";
        badge.style.left=(left+right)/2+"px";
        var b=badge.getBoundingClientRect(),box=[b.left,b.top,b.right,b.bottom];
        // Keep the approach visible, including a route returning towards the
        // bottom of the screen. Only the trail behind us may pass under the badge.
        badge.hidden=blocked.some(function(r){return overlap(r,box,5);}) ||
            touches(box,lines.filter(function(s){return s[2];}));
        if(!badge.hidden)blocked.push(box);
    }
    function priority(kind){
        if(/^(primary|secondary|trunk|motorway|tertiary|cycleway)$/.test(kind))return 3;
        if(/^(residential|unclassified|living_street|minor|road)$/.test(kind))return 2;
        return 1;
    }
    function paint(roads,state,frame,blocked,captions,lines,fragment){
        var w=frame.x,h=frame.y,following=state.following;
        showCurrent(roads,state,w,h,blocked,lines);
        if(state.guidance){
            var inset=state.guidance.topLeft;
            blocked.push(w>h?[0,0,inset[0],h]:[0,0,w,inset[1]]);
            blocked.push([0,h-state.guidance.bottomRight[1],w,h]);
        }
        var bounds=L.bounds([0,0],[w,h]),groups=new Map(),center=map.getCenter().lng;
        var view=map.getBounds(),south=view.getSouth(),north=view.getNorth(),west=view.getWest(),east=view.getEast();
        function project(lat,lon){
            return camera.toScreen(map.latLngToContainerPoint([lat,lon]));
        }
        roads.forEach(function(row){
            var name=row[0],rank=priority(row[1]),xy=row[3];
            if(!name || name.length>36 || (!badge.hidden && name===previous))return;
            if(following && rank===1 && (row[2]<0 || row[1]==="steps"))return;
            var delta=360*Math.round((center-xy[1])/360);
            var a=null;
            for(var i=2;i<xy.length;i+=2){
                var y=xy[i-2],x=xy[i-1]+delta,t=xy[i],s=xy[i+1]+delta;
                if(Math.min(x,s)>east || Math.max(x,s)<west || Math.min(y,t)>north || Math.max(y,t)<south){a=null;continue;}
                var b=project(t,s),clip=L.LineUtil.clipSegment(a || project(y,x),b,bounds);
                a=b;
                if(!clip)continue;
                var start=clip[0],end=clip[1],len=start.distanceTo(end);
                if(len<1)continue;
                var group=groups.get(name);
                if(!group){
                    group={name:name,rank:rank,pieces:[],length:0};
                    groups.set(name,group);
                }
                group.rank=Math.max(group.rank,rank);group.length+=len;
                group.pieces.push({a:start,b:end,len:len});
            }
        });
        var streets=Array.from(groups.values()).sort(function(a,b){
            return b.rank-a.rank || b.length-a.length || a.name.localeCompare(b.name);
        });
        streets.forEach(function(street){
            var major=street.rank===3,font=major?13:12,name=street.name;
            measure.font="600 "+font+'px Roboto,"Noto Sans SC",sans-serif';
            var width=Math.ceil(measure.measureText(name).width)+4,height=font+5;
            if(street.length<width+7 || width>Math.min(215,w*.62))return;
            var upright=/^[\u3400-\u9fff]+$/.test(name);
            var best=null;
            // Many offline ways end at tile edges. Score positions on the
            // original segments instead of joining discontinuous paths by name.
            street.pieces.forEach(function(part){
                var dx=(part.b.x-part.a.x)/part.len,dy=(part.b.y-part.a.y)/part.len;
                var angle=Math.atan2(dy,dx)*180/Math.PI;
                if(angle>90)angle-=180;
                if(angle<-90)angle+=180;
                var vertical=upright && Math.abs(angle)>50;
                var bw=Math.abs(dx)*width+Math.abs(dy)*height,bh=Math.abs(dy)*width+Math.abs(dx)*height;
                var count=Math.min(16,Math.max(1,Math.ceil(part.len/38)));
                for(var j=0;j<count;j++){
                    var t=(j+.5)/count,px=part.a.x+t*part.len*dx,py=part.a.y+t*part.len*dy;
                    var cost=Math.hypot(px-w/2,py-h/2)+Math.max(0,width-part.len)*.55;
                    if(best && best.cost<=cost)continue;
                    // Prefer text on its own street. Move to the shoulder only
                    // when the course or recorded line follows that street.
                    var attempts=following && street.rank===1?1:3;
                    for(var side=0;side<attempts;side++){
                        var offset=[0,20,-20][side],x=px-dy*offset,y=py+dx*offset;
                        var box=[x-bw/2,y-bh/2,x+bw/2,y+bh/2];
                        if(box[0]<6 || box[1]<5 || box[2]>w-6 || box[3]>h-19)break;
                        if(touches(box,lines))continue;
                        if(blocked.some(function(r){return overlap(box,r,7);}) ||
                            captions.some(function(r){return overlap(box,r,2);}))break;
                        var score=cost+(side?55:0);
                        if(!best || score<best.cost)best={x:x,y:y,box:box,angle:vertical?angle-Math.sign(angle)*90:angle,
                            vertical:vertical,cost:score};
                        break;
                    }
                }
            });
            if(!best)return;
            var anchor=L.DomUtil.create("div","map-landmark");
            L.DomUtil.setPosition(anchor,map.containerPointToLayerPoint(camera.fromScreen([best.x,best.y])));
            var el=L.DomUtil.create("span","ride-road-cross"+(major?" major":"")+(best.vertical?" vertical":""),anchor);
            el.style.setProperty("--road-angle",best.angle+"deg");
            el.textContent=name;fragment.appendChild(anchor);
            blocked.push(best.box);
        });
    }
    return {paint:paint,hide:hide};
};
