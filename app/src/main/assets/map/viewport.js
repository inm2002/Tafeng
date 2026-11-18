/* Geometry only: changing sheet coverage never implies a camera move. */
(function(root,factory) {
    var api=factory();
    if(typeof module!=="undefined" && module.exports)module.exports=api;
    if(root)root.RoadViewport=api;
})(typeof window!=="undefined"?window:null,function() {
    "use strict";
    function fraction(value) {
        var number=Number(value);
        return isFinite(number)?Math.max(0,Math.min(1,number)):0;
    }
    function layout(width,height,obscured,preview) {
        width=isFinite(width)?Math.max(1,width):1;
        height=isFinite(height)?Math.max(1,height):1;
        var covered=Math.round(height*fraction(obscured)), visible=height-covered;
        return {covered:covered,visible:visible,hidden:visible<48,compact:visible<280,
            topLeft:[Math.min(preview?18:26,width*.2),Math.min(preview?22:52,visible*.2)],
            bottomRight:[Math.min(preview?18:30,width*.2),covered+Math.min(preview?20:45,visible*.2)]};
    }
    function shouldInitialFit(pending,userMoved,active,geometry) {
        return pending && !userMoved && active && !geometry.hidden;
    }
    return {fraction:fraction,layout:layout,shouldInitialFit:shouldInitialFit};
});
