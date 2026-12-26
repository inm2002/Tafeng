// Leaflet owns the camera, including its non-interactive MapLibre layer. Rotate the whole
// geographic surface around its centre; keep controls in an unrotated, screen-sized frame.
window.rideHeadingCamera = function(map, reducedMotion) {
    "use strict";
    var world=map.getContainer(), north=document.getElementById("mapNorth");
    var controls=document.createElement("div");
    controls.className="map-control-frame leaflet-container";
    document.body.appendChild(controls);
    controls.appendChild(world.querySelector(".leaflet-control-container"));
    var heading=null, direct=false, moving=false, courseUp=true, following=true, active=true, overview=false;
    var angle=0, frame=0, side=0, previousFix=null, pointers=new Set();
    var browsing=true, lead=L.point(0,0);
    function delta(from,to){return ((to-from+540)%360+360)%360-180;}
    function rotate(point,degrees) {
        var r=degrees*Math.PI/180,c=Math.cos(r),s=Math.sin(r);
        return L.point(point.x*c-point.y*s,point.x*s+point.y*c);
    }
    function screenSize(){return L.point(document.documentElement.clientWidth,document.documentElement.clientHeight);}
    function fromScreen(point) {
        return rotate(L.point(point).subtract(screenSize().divideBy(2)).subtract(lead),angle).add(map.getSize().divideBy(2));
    }
    function toScreen(point) {
        return rotate(point.subtract(map.getSize().divideBy(2)),-angle).add(lead).add(screenSize().divideBy(2));
    }
    function cancel(){cancelAnimationFrame(frame);frame=0;}
    function paint(degrees) {
        angle=degrees;
        document.body.style.setProperty("--map-turn",-angle+"deg");
        north.hidden=heading===null;
    }
    // Size changes happen at mode switches and screen resize, never once per animation frame.
    function sizeSurface(expanded) {
        // Rotate about the rider, not the geometric centre of the phone. Extra surface
        // on the trailing edge keeps the far corners covered at every heading.
        var size=screenSize(),wide=size.x>size.y,offset=L.point(0,0);
        if(!browsing){
            offset.x=wide?Math.round(Math.min(150,size.x*.15)):0;
            offset.y=Math.round(Math.min(120,size.y*(wide ? .05 : .15)));
        }
        var next=expanded?Math.ceil(Math.hypot(size.x+2*offset.x,size.y+2*offset.y)):0;
        if(next===side && offset.equals(lead))return;
        var center=map.getCenter(),zoom=map.getZoom();
        side=next;lead=offset;
        world.style.setProperty("--lead-x",lead.x+"px");
        world.style.setProperty("--lead-y",lead.y+"px");
        world.style.setProperty("--camera-size",side+"px");
        world.classList.toggle("course-camera",!!side);
        map.invalidateSize({pan:false,animate:false});
        map.setView(center,zoom,{reset:true,animate:false});
    }
    function turn(to,immediate) {
        cancel();
        if(Math.abs(to)>.01)sizeSurface(true);
        var start=angle,change=delta(start,to),begin=performance.now();
        function finish(){paint(to);if(to===0)sizeSurface(false);if(Math.abs(change)>.01)map.fire("headingend");}
        if(immediate || reducedMotion || Math.abs(change)<1){finish();return;}
        function step(t) {
            var f=Math.min(1,(t-begin)/240);
            if(f>=1){frame=0;finish();return;}
            paint(start+change*(1-Math.pow(1-f,3)));
            frame=requestAnimationFrame(step);
        }
        frame=requestAnimationFrame(step);
    }
    function mark() {
        north.hidden=heading===null;
        var dot=world.querySelector(".rider-dot");
        if(!dot)return;
        dot.classList.toggle("directed",heading!==null);
        if(heading!==null)dot.style.setProperty("--travel-bearing",heading+"deg");
    }
    function accept(value,immediate) {
        var normalized=(value%360+360)%360;
        if(heading!==null && Math.abs(delta(heading,normalized))<5)return;
        heading=normalized;mark();
        if(active && courseUp && following && !overview && !pointers.size)turn(heading,immediate);
    }
    // Leaflet's wheel, double tap and pinch use map.mouseEventToContainerPoint. Its
    // single-finger/mouse drag uses raw client coordinates in Draggable instead.
    var nativePoint=map.mouseEventToContainerPoint.bind(map);
    map.mouseEventToContainerPoint=function(event) {
        return side?fromScreen([event.clientX,event.clientY]):nativePoint(event);
    };
    map.dragging._draggable.on("predrag",function(){
        if(!side)return;
        var e=this._lastEvent,point=e.touches?e.touches[0]:e;
        var move=L.point(point.clientX,point.clientY).subtract(this._startPoint);
        this._newPos=this._startPos.add(rotate(move,angle));
    });
    world.addEventListener("keydown",function(e){
        if(!side || !map.keyboard.enabled() || e.altKey || e.ctrlKey || e.metaKey)return;
        var arrows={ArrowLeft:[-1,0],ArrowRight:[1,0],ArrowUp:[0,-1],ArrowDown:[0,1]};
        if(!arrows[e.key])return;
        e.preventDefault();e.stopPropagation();
        following=false;cancel();map.fire("dragstart");
        map.panBy(rotate(L.point(arrows[e.key]).multiplyBy(map.options.keyboardPanDelta*(e.shiftKey?3:1)),angle));
    });
    return {
        set:function(up,canMove,bearing,immediate){
            var changed=courseUp!==up;
            courseUp=!!up;moving=!!canMove;
            direct=moving && typeof bearing==="number" && Number.isFinite(bearing);
            if(!moving)previousFix=null;
            if(changed)overview=false;
            if(active && direct)accept(bearing,immediate);
            if(active && changed)turn(courseUp && heading!==null?heading:0,immediate);
        },
        // Some receivers omit course over ground. Require a fresh, uninterrupted
        // baseline of at least 15 m while the recorder independently reports motion.
        fix:function(point,at,cut) {
            if(!active || !moving || direct || cut || Math.abs(Date.now()-at)>5500)previousFix=null;
            if(!active || !moving || direct || Math.abs(Date.now()-at)>5500)return;
            var p=L.latLng(point);
            if(!previousFix || at<=previousFix.at || at-previousFix.at>8000){previousFix={p:p,at:at};return;}
            var distance=p.distanceTo(previousFix.p);
            if(distance>(at-previousFix.at)*.045+15){previousFix={p:p,at:at};return;}
            if(distance<15)return;
            var a=previousFix.p.lat*Math.PI/180,b=p.lat*Math.PI/180,dl=(p.lng-previousFix.p.lng)*Math.PI/180;
            accept(Math.atan2(Math.sin(dl)*Math.cos(b),Math.cos(a)*Math.sin(b)-Math.sin(a)*Math.cos(b)*Math.cos(dl))*180/Math.PI);
            previousFix={p:p,at:at};
        },
        input:function(e){pointers.add(e.pointerId);cancel();},
        release:function(e){
            if(!pointers.delete(e.pointerId) || pointers.size)return;
            if(active && courseUp && following && !overview && heading!==null)turn(heading,false);
        },
        pointerCount:function(){return pointers.size;},
        bearing:function(){return moving?heading:null;},
        follow:function(value){following=value;overview=false;if(!value)cancel();else if(active && courseUp && heading!==null && !pointers.size)turn(heading,false);},
        fit:function(){overview=true;turn(0,true);},
        active:function(value){active=value;previousFix=null;if(!active){cancel();pointers.clear();}else if(courseUp && following && heading!==null)turn(heading,false);},
        resize:function(){sizeSurface(!!side);},
        browse:function(value){browsing=value;sizeSurface(!!side);},
        mark:mark,fromScreen:fromScreen,toScreen:toScreen,screenSize:screenSize
    };
};
