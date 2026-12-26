// Read the point features that came with the standard basemap. No geocoder,
// extra tile requests or dependency on the availability of remote font glyphs.
window.vectorLandmarks=function(camera){
    "use strict";
    // [icon, priority, first Leaflet zoom], matching MapLandmarks.kt. The source
    // tiles stop at z14 even when the rider is looking at a single intersection.
    var types=new Map();
    function group(names,kind,rank,zoom,fallback){
        var type=[kind,rank,zoom,fallback];
        names.split(" ").forEach(function(name){types.set(name,type);});
    }
    group("hospital","health",96,15);
    group("station halt subway","station",94,15);
    group("ferry_terminal","ferry",94,15);
    group("university college","school",91,15);
    group("park garden national_park","park",89,14);
    group("bicycle","bike",88,16);
    group("bicycle_repair_station","bike",88,16,"修车点");
    group("drinking_water","water",88,16,"饮水点");
    group("museum attraction viewpoint zoo stadium sports_centre castle monument memorial","sight",85,15);
    group("government townhall library theatre police","building",84,15);
    group("mall department_store","shop",82,15);
    group("school","school",79,15);
    group("bus_station","bus",75,16);
    group("supermarket convenience greengrocer marketplace","shop",72,16);
    group("toilets","toilet",69,16,"卫生间");
    group("bus_stop bus","bus",66,16);
    group("office commercial","building",61,16);
    group("residential","building",60,17);
    group("cinema art_gallery gallery artwork arts_centre place_of_worship","sight",59,16);
    group("pharmacy clinic dentist","health",57,17);
    group("hotel guest_house hostel motel apartment lodging","hotel",56,16);
    group("building post_office fire_station kindergarten","building",55,17);
    group("bank atm","bank",49,17);
    group("restaurant fast_food food_court bar pub biergarten","food",43,17);
    group("cafe ice_cream bakery beverages confectionery","coffee",40,17);
    group("shop clothing_store grocery books alcohol_shop car car_repair hairdresser","shop",35,17);
    group("gate entrance subway_entrance","gate",28,18);
    var house=["number",15,19];

    // Android 8 can still have a WebView without Unicode property escapes.
    var letter;
    try {letter=new RegExp("\\p{L}","u");}
    catch(_){letter=/[a-zA-ZÀ-ɏ一-鿿ぁ-ヿ가-힣]/;}
    function nameOf(p,type){
        // A door number is only valid on the dedicated address layer. Keep
        // entrances like A口 distinct, and never turn a numeric shop name into an address.
        if(type===house){
            var number=String(p.housenumber || "").trim();
            return /^[A-Za-z]?[0-9]{1,6}(?:-[0-9]{1,5})?[A-Za-z]?号?$/.test(number)?number:"";
        }
        var text=p["name:zh-Hans"] || p["name:zh"] || p["name:zh-Hant"] || p.name || p["name:en"] || p.name_en;
        if(type[3]){
            if(p.access && !["yes","public","permissive"].includes(p.access))return "";
            if(type[0]==="water" && p.drinking_water==="no")return "";
            text=text || type[3];
        }
        if(type[0]==="gate" && !text)text=p.ref;
        if(typeof text!=="string" || text.length>256)return "";
        text=text.replace(/[\s\u0000-\u001f\u007f-\u009f\u200b-\u200f\u202a-\u202e\u2060-\u206f]+/g," ").trim()
            .replace(/([一-鿿]) (?:[-/·] )?[A-Za-zÀ-ÿ]+ [A-Za-zÀ-ÿ .,'()-]+$/,"$1");
        if(type[0]==="gate" && /^(?:[A-Za-z][0-9]?|[0-9]{1,2}[A-Za-z]?)$/.test(text))
            return text+(/^[0-9]+$/.test(text)?"号口":"口");
        return text.length<=48 && text!=="未命名" && letter.test(text)?text:"";
    }
    function collect(gl,layer,output){
        var points=gl.querySourceFeatures("openmaptiles",{sourceLayer:layer,filter:["==","$type","Point"]});
        points.forEach(function(feature){
            var p=feature.properties, type=layer==="housenumber"?house:types.get(p.subclass) || types.get(p.class);
            if(!type || p.access==="no" || p.access==="private" || p.indoor && p.indoor!=="no" && p.indoor!=="0")return;
            var name=nameOf(p,type);
            if(!name)return;
            // OpenFreeMap groups equal door numbers from different streets into
            // one MultiPoint. Each coordinate is a separate physical address.
            var geometry=feature.geometry;
            function add(xy){
                if(!Number.isFinite(xy[0]) || !Number.isFinite(xy[1]))return;
                output.push([xy[1],xy[0],name,type[0],type[1],type[2],Number(p.rank)||0]);
            }
            if(geometry.type==="Point")add(geometry.coordinates);
            else if(geometry.type==="MultiPoint")geometry.coordinates.forEach(add);
        });
    }
    // querySourceFeatures decodes all renderable tiles. Heading, GPS and fractional
    // zoom changes only need to re-project the cached candidates, not re-query them.
    var previous=null,buffers=[],rows=[],symbols=[],addresses=false,roads=[],roadZoom=false;
    var styled=new WeakSet();
    function prepareRoads(gl){
        if(styled.has(gl))return;
        // Leave route shields, boundaries and zoomed-out maps unchanged.
        // GL zoom is one below Leaflet, which rounds tile zooms at .5.
        gl.getStyle().layers.forEach(function(layer){
            if(layer["source-layer"]!=="transportation_name" || !/^highway[-_]name/.test(layer.id))return;
            if(layer.minzoom>=14.5)gl.setLayoutProperty(layer.id,"visibility","none");
            else gl.setLayerZoomRange(layer.id,layer.minzoom||0,14.5);
        });
        styled.add(gl);
    }
    function clear(){
        previous=null;buffers=[];symbols=[];rows=[];roads=[];return rows;
    }
    function read(gl){
        var source=gl && gl.style && gl.style.sourceCaches && gl.style.sourceCaches.openmaptiles;
        if(!source)return clear();
        try {
            var active=source.getRenderableIds().map(function(id){return source.getTileByID(id).latestRawTileData;});
            // The GL zoom is one below Leaflet. At closer zooms the same z14
            // source tile is reused, but house numbers now become eligible.
            var near=gl.getZoom()>=17.5,streets=!!camera && gl.getZoom()>=14.5;
            if(previous===gl && near===addresses && streets===roadZoom && active.length===buffers.length && active.every(function(b,i){return b===buffers[i];}))
                return rows;
            if(!active.length)return clear();
            if(gl!==previous)symbols=gl.getStyle().layers.filter(function(l){return l.type==="symbol";})
                .map(function(l){return l.id;});
            previous=gl;buffers=active;rows=[];addresses=near;
            collect(gl,"poi",rows);
            collect(gl,"park",rows);
            if(near)collect(gl,"housenumber",rows);
            roadZoom=streets;
            roads=streets?window.rideRoadGeometry.read(gl):[];
            if(roads.length)prepareRoads(gl);
            return rows;
        } catch(_){return clear();} // A style swap must not interrupt the local map or controls.
    }
    // GL has already placed the street names. Test the short list of final
    // label positions, in the unrotated coordinate space of the basemap.
    function occupied(x,y,width,height){
        if(!previous || !symbols.length)return false;
        var bottom=y+(height || 20)-3;
        var box=[[x+2,y+3],[x+width-2,bottom]];
        if(camera){
            var bounds=L.bounds([box[0],box[1],[x+2,bottom],[x+width-2,y+3]].map(camera.fromScreen));
            box=[[bounds.min.x,bounds.min.y],[bounds.max.x,bounds.max.y]];
        }
        try {return previous.queryRenderedFeatures(box,{layers:symbols}).length>0;}
        catch(_){return false;}
    }
    return {read:read,occupied:occupied,roads:function(){return roads;}};
};
