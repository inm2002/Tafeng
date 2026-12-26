// Place the same kinds of names on both maps. Keep geometry in upright CSS
// pixels, including when the underlying geographic surface follows the bike.
window.landmarkLayout=function(){
    "use strict";
    var measure=document.createElement("canvas").getContext("2d"),previous=new Map();
    function style(tier,large){
        var main=tier==="main",detail=tier==="detail";
        var icon=(main?16:detail?13:14)+(large?1:0);
        var size=detail?(large?12:11.5):(main?13:12)+(large?1:0);
        var weight=main?600:detail?400:500;
        return {tier:tier,size:size,icon:icon,gap:main?4:detail?2:3,weight:weight,
            font:weight+" "+size+'px Roboto,"Noto Sans SC",sans-serif'};
    }
    function choices(item,width,style,screen){
        var text={dx:-width/2,dy:-10,w:width,h:20,mode:"text-only"};
        if(item.kind==="number")return [text];
        var icon=style.icon,w=width+icon+style.gap,h=icon+18;
        var options=[
            {dx:-icon/2,dy:-10,w:w,h:20,mode:"right"},
            {dx:icon/2-w,dy:-10,w:w,h:20,mode:"left"}
        ];
        if(item.x<screen.w/2)options.reverse();
        // Keep the symbol on its geographic point, even if the name moves.
        var stack=Math.max(width,icon);
        options.push({dx:-stack/2,dy:-18-icon/2,w:stack,h:h,mode:"stacked above"},
            {dx:-stack/2,dy:-icon/2,w:stack,h:h,mode:"stacked below"});
        var last=previous.get(item.key);
        var i=options.findIndex(function(o){return o.mode===last;});
        if(i>0)options.unshift(options.splice(i,1)[0]);
        if(style.tier==="main" || screen.mode==="draw" && Math.abs(item.y-screen.h/2)<26){
            // A route or crosshair can occupy the exact point. Never move the icon to a different street.
            options.push({dx:text.dx,dy:-35,w:width,h:20,mode:text.mode},
                {dx:text.dx,dy:15,w:width,h:20,mode:text.mode});
        }
        if(item.rank>=55 || item.kind==="gate")
            options.push({dx:-icon/2,dy:-10,w:icon,h:20,mode:"icon-only"});
        return options;
    }
    function clashes(rects,x,y,w,h,gap){
        return rects.some(function(r){
            return x+w+gap>r[0] && x-gap<r[2] && y+h+gap>r[1] && y-gap<r[3];
        });
    }
    function crosses(lines,x,y,w,h){
        if(!lines.length)return false;
        var bounds=L.bounds([x-7,y-7],[x+w+7,y+h+7]);
        return lines.some(function(s){
            return !!L.LineUtil.clipSegment(s[0],s[1],bounds);
        });
    }
    return function(items,screen,blocked,captions,lines,occupied,emit){
        var large=screen.following && !screen.compact,next=new Map(),placed=[],rects=[];
        var main=style("main",large),secondary=style("secondary",large),detail=style("detail",large);
        var scale=Math.max(.75,Math.min(1.25,1+(17-screen.zoom)*.12));
        // Thin by neighbourhood, not a quota for the whole screen. Empty streets
        // can still show a cafe; a shopping centre cannot crowd out the next block.
        items.sort(function(a,b){
            return b.rank-a.rank || a.order-b.order || previous.has(b.key)-previous.has(a.key) ||
                a.lat-b.lat || a.lon-b.lon;
        });
        items.forEach(function(item){
            var metric=item.rank>=79?main:item.rank>=55?secondary:detail;
            var distance=screen.compact?80:large?(metric===main?63:metric===secondary?75:93):
                item.kind==="number"?23:metric===main?31:metric===secondary?36:44;
            var gap=screen.compact?12:large?(metric===detail?14:9):metric===detail?7:5;
            if(placed.some(function(a){
                var d=Math.hypot(a.x-item.x,a.y-item.y);
                if(d<distance*scale)return true;
                // A shop and its index entry can be on opposite sides of a tile boundary.
                // Names alone do not identify branches of a chain or identical house numbers.
                if(a.name!==item.name || item.kind==="number")return false;
                // Parks and campuses often have a centre point as well as a label
                // for the grounds. Their anchors can be farther apart than shops.
                var area=item.kind==="park" || item.kind==="school";
                return d<72 || item.point.distanceTo(a.point)<(area?180:30);
            }))return;
            if(measure.font!==metric.font)measure.font=metric.font;
            var width=Math.ceil(measure.measureText(item.name).width)+2;
            var options=choices(item,width,metric,screen);
            for(var i=0;i<options.length;i++){
                var o=options[i],x=item.x+o.dx,y=item.y+o.dy;
                if(x<5 || x+o.w>screen.w-5 || y<4 || y+o.h>screen.h-17)continue;
                if(clashes(blocked,x,y,o.w,o.h,3) || clashes(rects,x,y,o.w,o.h,gap) ||
                    clashes(captions,x,y,o.w,o.h,2) || crosses(lines,x,y,o.w,o.h))continue;
                if(item.vector && occupied(x,y,o.w,o.h))continue;
                rects.push([x,y,x+o.w,y+o.h]);
                placed.push(item);next.set(item.key,o.mode);
                emit(item,o,metric,large);break;
            }
        });
        previous=next;
    };
};
