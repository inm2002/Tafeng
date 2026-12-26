// The road underneath the bike is independent of the next turn in the roadbook.
// Read only the tiles already used by the map. Never move the recorded fix.
window.rideRoadGeometry=(function(){
    "use strict";
    function roadName(p){
        var name=p["name:zh-Hans"] || p["name:zh"] || p.name || p["name:zh-Hant"] || p.ref;
        if(typeof name!=="string" || name.length>96)return "";
        return name.replace(/[\s\u0000-\u001f\u007f-\u009f\u200b-\u200f\u202a-\u202e\u2060-\u206f]+/g," ").trim();
    }
    // Mapsforge and OpenMapTiles share [name, highway, layer, lat/lon pairs].
    function read(gl){
        var result=[];
        var features=gl.querySourceFeatures("openmaptiles",{sourceLayer:"transportation_name",
            filter:["==","$type","LineString"]});
        features.forEach(function(f){
            var p=f.properties,kind=p.subclass || p.class,name=roadName(p);
            if(!name || !kind || /^(rail|transit|ferry|aerialway|aeroway|runway|railway)$/.test(p.class))return;
            var shape=f.geometry;
            function add(path){
                if(path.length<2)return;
                var xy=[];
                for(var i=0;i<path.length;i++){
                    if(!Number.isFinite(path[i][0]) || !Number.isFinite(path[i][1]))return;
                    xy.push(path[i][1],path[i][0]);
                }
                result.push([name,kind,Number(p.layer)||0,xy]);
            }
            if(shape.type==="LineString")add(shape.coordinates);
            else if(shape.type==="MultiLineString")shape.coordinates.forEach(add);
        });
        return result;
    }
    function distanceToSegment(x,y,dx,dy){
        var t=Math.max(0,Math.min(1,-(x*dx+y*dy)/(dx*dx+dy*dy)));
        return Math.hypot(x+t*dx,y+t*dy);
    }
    function current(roads,fix,bearing,previous){
        if(!fix)return "";
        var lat=fix[0],lon=fix[1],scale=111320*Math.cos(lat*Math.PI/180);
        var directed=Number.isFinite(bearing),rad=bearing*Math.PI/180,ux=Math.sin(rad),uy=Math.cos(rad);
        var scores=new Map();
        roads.forEach(function(road){
            var name=road[0],kind=road[1],level=road[2],xy=road[3];
            // Keep nearby paths as competing geometry. An unnamed lane, steps
            // or a motorway must never lend the rider a neighbouring street name.
            var eligible=!/^((motorway|trunk)(_link)?|steps|footway|platform|construction|corridor)$/.test(kind);
            var x=(xy[1]-lon)*scale,y=(xy[0]-lat)*111320;
            for(var i=2;i<xy.length;i+=2){
                var a=x,b=y;
                x=(xy[i+1]-lon)*scale;y=(xy[i]-lat)*111320;
                if(Math.min(a,x)>18 || Math.max(a,x)<-18 || Math.min(b,y)>18 || Math.max(b,y)<-18)continue;
                var dx=x-a,dy=y-b,len=Math.hypot(dx,dy);
                if(len<.25)continue;
                var d=distanceToSegment(a,b,dx,dy);
                if(d>(name && name===previous?17:14))continue;
                // Both directions on a road share its name. Near a junction
                // prefer the aligned street, with a small margin against GPS jitter.
                var align=directed?Math.abs((dx*ux+dy*uy)/len):1;
                if(align<.48)continue;
                var score=d+(1-align)*20+(level===0?0:3)-(name && name===previous?3:0);
                var key=eligible?name:"";
                if(!scores.has(key) || scores.get(key)>score)scores.set(key,score);
            }
        });
        var best="",first=Infinity,next=Infinity;
        scores.forEach(function(score,name){
            if(score<first){next=first;first=score;best=name;}
            else if(score<next)next=score;
        });
        // A first fix between equally plausible roads is not a road match.
        return next-first<2 || first>15?"":best;
    }
    return {read:read,current:current};
})();
