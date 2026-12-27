// Run with Node and playwright-core. MAP_BROWSER can override the Chrome executable.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const {chromium} = require(process.env.PLAYWRIGHT_CORE || "playwright-core");
const assets = path.resolve(__dirname, "../../main/assets/map");
const origin = "https://appassets.androidplatform.net";
const localPacks = [
    {id:"seaside",name:"滨海地区",credit:"滨海地图署名",min:10,max:17,bounds:[116,37,117,38]},
    {id:"lake",name:"西湖与周边",credit:"西湖地区地图署名",min:11,max:16,bounds:[120.116,30.216,120.17,30.272]},
    {id:"date",name:"跨日界线地区",credit:"日期变更线测试",min:7,max:13,bounds:[179.5,-1,-179.5,1]}
];
const recorded = [[[30.238,120.134],[30.246,120.143],[30.254,120.151]]];
const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAOgGjd0AAAAASUVORK5CYII=","base64");
// Optional local West Lake TMS/WebP fixture for visual inspection; tests need no tile downloads.
let localTiles;
if(process.env.MAP_QA_MBTILES){
    const {DatabaseSync}=require("node:sqlite");
    const db=new DatabaseSync(process.env.MAP_QA_MBTILES,{readOnly:true});
    localTiles=db.prepare("SELECT tile_data FROM tiles WHERE zoom_level=? AND tile_column=? AND tile_row=?");
}
const types = {".js":"application/javascript",".css":"text/css",".html":"text/html",".json":"application/json"};
const shotDir = process.env.MAP_SCREENSHOTS;
async function snapshot(page,name){
    if(!shotDir)return;
    fs.mkdirSync(shotDir,{recursive:true});
    await page.waitForFunction(()=>Array.from(document.querySelectorAll(".leaflet-tile-loaded")).every(tile=>Number(getComputedStyle(tile).opacity)===1));
    await page.screenshot({path:path.join(shotDir,name+".png")});
}
// Test MapLibre's real source decoding, including overzoom of z14 road tiles.
// A minimal MVT v2 point layer: string attributes, one MoveTo per feature.
function poiLayer(url,points,layer="poi"){
    const [z,x,y]=url.pathname.replace(/\.pbf$/,"").split("/").slice(-3).map(Number);
    const n=2**z, extent=4096, keys=[],values=[],features=[];
    const uint=v=>v<128?[v]:[(v&127)|128,...uint(v>>>7)];
    const bytes=(tag,data)=>[tag,...uint(data.length),...data];
    const str=(tag,s)=>bytes(tag,Buffer.from(s));
    const index=(arr,v)=>arr.includes(v)?arr.indexOf(v):arr.push(v)-1;
    for(const [lat,lon,props,extra=[]] of points){
        const u=(lon+180)/360*n-x,v=(1-Math.asinh(Math.tan(lat*Math.PI/180))/Math.PI)/2*n-y;
        if(u<0 || u>=1 || v<0 || v>=1)continue;
        const tags=Object.entries(props).flatMap(([k,val])=>[...uint(index(keys,k)),...uint(index(values,val))]);
        // MVT can encode several addresses with one set of tags.
        let px=Math.round(u*extent),py=Math.round(v*extent);
        const zig=value=>(value<<1)^(value>>31);
        const move=[...uint(9+8*extra.length),...uint(zig(px)),...uint(zig(py))];
        for(const [a,b] of extra){
            const dx=Math.round(((b+180)/360*n-x)*extent);
            const dy=Math.round(((1-Math.asinh(Math.tan(a*Math.PI/180))/Math.PI)/2*n-y)*extent);
            move.push(...uint(zig(dx-px)),...uint(zig(dy-py)));px=dx;py=dy;
        }
        features.push(...bytes(18,[...bytes(18,tags),24,1,...bytes(34,move)]));
    }
    if(!features.length)return Buffer.alloc(0);
    return Buffer.from(bytes(26,[...str(10,layer),...features,...keys.flatMap(k=>str(26,k)),
        ...values.flatMap(v=>bytes(34,str(10,v))),40,...uint(extent),120,2]));
}
async function fixture(browser,query,{site=origin,packs=localPacks,landmarks={},track=[],routePoints=recorded,pauseLinks=[],failRoute=false,noWebGL=false,terrainInfo={available:false,enabled:false},terrainCells=[[3414,1686,true],[3415,1686,false]],size={width:320,height:420},deviceScaleFactor=1,touch=false,onlineFailure=false,localFailure,vectorFixture=false,clock=false,offline=false,liveStart={}}={}){
    const page = await browser.newPage({viewport:size,deviceScaleFactor,hasTouch:touch,isMobile:touch});
    const state = {persisted:[],shadeTiles:0,onlineTiles:0,failTiles:onlineFailure,failRoute,track,packs,localTiles:[],onlineFailures:0,onlineSuccesses:0,onlineUrls:[],blockedTiles:0};
    state.liveEvents=[];state.trimPicks=[];state.landmarkKeys=[];state.landmarkOverlays=0;
    if(clock)await page.clock.install();
    if(offline)await page.addInitScript(()=>Object.defineProperty(navigator,"onLine",{configurable:true,get:()=>false}));
    const errors = [];
    page.on("pageerror",e=>errors.push(e.stack || e.message));
    await page.route("**/*",async route=>{
        const u=new URL(route.request().url()), file=u.pathname.replace(/^\/map\//,"");
        if(u.origin!==site){
            state.onlineTiles++;
            state.onlineUrls.push(u.href);
            if(vectorFixture && u.pathname.endsWith(".pbf")){
                if(state.failTiles){state.onlineFailures++;return route.fulfill({status:state.failTiles==="notFound"?404:503,headers:{"Access-Control-Allow-Origin":"*"}});}
                state.onlineSuccesses++;
                // A full-width road through the centre of each tile, in a real MVT layer.
                const mvt=Buffer.from([26,26,10,5,114,111,97,100,115,18,12,24,2,34,8,9,0,128,32,10,254,63,0,40,128,32,120,2]);
                const body=vectorFixture.poi?Buffer.concat([mvt,poiLayer(u,vectorFixture.poi),
                    poiLayer(u,vectorFixture.addresses||[],"housenumber")]):mvt;
                return route.fulfill({contentType:"application/x-protobuf",headers:{"Access-Control-Allow-Origin":"*"},body});
            }
            if(state.failTiles==="stall")return;
            const failure=typeof state.failTiles==="function"?state.failTiles(u):state.failTiles;
            return failure?route.abort("failed"):route.fulfill({contentType:"image/png",body:png});
        }
        if(file==="unavailable-tile"){state.blockedTiles++;return route.fulfill({status:503,headers:{"Cache-Control":"no-store"}});}
        if(file==="terrain.json")return route.fulfill({json:terrainInfo});
        if(file==="open-layers" || file==="update-layers")return route.abort("aborted");
        if(file==="live-tap" || file==="live-detached"){
            state.liveEvents.push(file);
            return route.abort("aborted");
        }
        if(file==="trim-pick"){
            state.trimPicks.push(u.searchParams.get("indices").split(",").map(Number));
            return route.abort("aborted");
        }
        if(file==="terrain-preference"){
            terrainInfo.enabled=u.searchParams.get("enabled")==="true";
            return route.abort("aborted");
        }
        if(file==="terrain-coverage.json")return route.fulfill({json:terrainCells});
        if(file.startsWith("terrain/12/")){state.shadeTiles++;return route.fulfill({contentType:"image/png",body:png});}
        if(file==="select-source"){
            state.persisted.push(u.searchParams.get("source"));
            // Android consumes this navigation in shouldOverrideUrlLoading.
            return route.abort("aborted");
        }
        if(file==="packs.json"){
            const snapshot=state.packs;
            if(liveStart.packs)await liveStart.packs;
            return route.fulfill({json:snapshot});
        }
        if(file==="landmarks.json"){
            const json={},keys=(u.searchParams.get("tiles")||"").split(",");
            if(u.searchParams.get("overlay")==="1")state.landmarkOverlays++;
            if(keys.length>32)return route.fulfill({status:400});
            for(const key of keys){
                state.landmarkKeys.push(key);
                const [id,z,x,y]=key.split("/"), size=2**Number(z);
                // Unlike the PNG request, tile keys never include theme or bitmap size.
                const inTile=([lat,lon])=>
                    Math.floor((lon+180)/360*size)===Number(x) &&
                    Math.floor((1-Math.asinh(Math.tan(lat*Math.PI/180))/Math.PI)/2*size)===Number(y);
                const points=(landmarks[id]||[]).filter(inTile);
                const roads=u.searchParams.get("rideNames")==="1" && Number(z)>=16 ?
                    liveStart.roads?.filter(r=>inTile(r[3])):undefined;
                json[key]={points,roads,restricted:state.restricted?.filter(inTile),boxes:state.printedLabels?.(Number(z),Number(x),Number(y))||[]};
            }
            return route.fulfill({json});
        }
        if(file==="route.json")return state.failRoute?route.fulfill({status:503}):route.fulfill({json:routePoints});
        if(file==="pause-links.json")return route.fulfill({json:pauseLinks});
        if(file==="replay.json")return route.fulfill({json:[]});
        if(file==="track.json"){
            if(liveStart.track)await liveStart.track;
            if(liveStart.cursors)liveStart.cursors.push(Number(u.searchParams.get("row")));
            // Keep the same page size as Store.routeUpdates.
            return liveStart.failTrack?route.fulfill({status:503}):route.fulfill({json:state.track.splice(0,1200)});
        }
        if(file.startsWith("tiles/")){
            state.localTiles.push(file);
            const miss=localFailure && localFailure(file.split("/"));
            if(miss==="corrupt")return route.fulfill({contentType:"image/png",body:Buffer.from("bad")});
            if(miss)return route.fulfill({status:404});
            if(localTiles && file.startsWith("tiles/lake/")){
                const [z,x,y]=file.slice("tiles/lake/".length).split("/").map(Number);
                const hit=localTiles.get(z,x,2**z-1-y);
                if(hit)return route.fulfill({contentType:"image/webp",body:Buffer.from(hit.tile_data)});
            }
            return route.fulfill({contentType:"image/png",body:png});
        }
        if(vectorFixture && (file==="online-positron.json" || file==="online-dark.json"))return route.fulfill({json:{version:8,
            sources:{openmaptiles:{type:"vector",tiles:["https://tiles.openfreemap.org/test/{z}/{x}/{y}.pbf"],maxzoom:vectorFixture.poi?14:18}},
            layers:[{id:"paper",type:"background"},{id:"line",source:"openmaptiles","source-layer":"roads",type:"line",
                paint:{"line-color":"#ff1200","line-width":5}},
                {id:"street-name",type:"symbol",source:"openmaptiles","source-layer":"transportation_name"}]}});
        if(!/^[a-z.\-]+$/.test(file) || !fs.existsSync(path.join(assets,file)))return route.fulfill({status:404});
        if(noWebGL && (file==="maplibre-gl.js" || file==="leaflet-maplibre-gl.js"))return route.fulfill({contentType:types[".js"],body:""});
        let body=fs.readFileSync(path.join(assets,file),"utf8");
        // Observe the actual Leaflet camera/renderers without exposing test hooks in the app.
        if(file==="leaflet.js")body+="\n;L.Map.addInitHook(function(){window.testMap=this;});";
        if(file==="ride.js")body+="\n;window.testInitialTurn=document.body.style.getPropertyValue('--map-turn');";
        return route.fulfill({contentType:types[path.extname(file)],body});
    });
    await page.goto(site+"/map/index.html?"+query);
    await page.waitForFunction(early=>(document.body.classList.contains("live") ?
        typeof window.setLiveMapState==="function" : typeof window.setMapBrowsing==="function") &&
        (early || document.querySelector("#source").textContent),!!liveStart.packs);
    return {page,state,errors};
}
const offlineFixture=(browser,query,options={})=>fixture(browser,query,{...options,offline:true});
// Mirror RideMap.kt: initialize the native course-up camera before the first frame,
// then enable gestures without waking the tools. No separate "browse" mode.
async function liveFixture(browser,{offline=true,region="lake",source="vector",theme="light",bearing,...options}={}){
    const query=new URLSearchParams({mode:"live",layerPicker:"native",courseUp:true,moving:bearing!=null,
        source,priority:offline?"offline":"online",region,theme});
    if(bearing!=null)query.set("bearing",bearing);
    const result=await fixture(browser,query,{size:{width:393,height:790},offline,...options});
    assert.ok(await result.page.evaluate(()=>document.body.classList.contains("direct-live")),"native camera initialized before host input");
    await result.page.evaluate(()=>setLiveMapState(true,false,false));
    return result;
}
async function selectTerrainByVisibleFrame(browser){
    const {page,errors}=await fixture(browser,"mode=terrain-select&source=street&lat=30.26&lon=120.16");
    const read=()=>page.evaluate(()=>window.selectedTerrainBounds());
    const [w,s,e,n]=await read();
    assert.ok(w<120.16 && e>120.16 && s<30.26 && n>30.26);
    await page.mouse.move(130,165);await page.mouse.down();await page.mouse.move(212,165,{steps:8});await page.mouse.up();
    await page.waitForFunction((west)=>window.selectedTerrainBounds()[0]<west-.001,w);
    await page.mouse.move(160,210);await page.mouse.wheel(0,-320);
    await page.waitForFunction((old)=>{const a=window.selectedTerrainBounds();return a[2]-a[0]<old*.8;},e-w);
    await page.waitForFunction(()=>!testMap._animatingZoom);
    await page.evaluate(()=>{testMap.stop();testMap.setView([.1,179.995],10,{animate:false});});
    const across=await read();assert.ok(across[0]>179 && across[2]<-179 && across[3]>across[1],JSON.stringify(across));
    await page.setViewportSize({width:600,height:300});
    await page.waitForFunction(()=>testMap.getSize().x===600);
    const b=await page.locator(".terrain-select-frame").boundingBox();
    const expected=await page.evaluate(({x,y})=>testMap.containerPointToLatLng([x,y]).wrap(),b);
    const rotated=await read();assert.ok(Math.abs(expected.lat-rotated[3])<1e-6 && Math.abs(expected.lng-rotated[0])<1e-6);
    assert.deepEqual(errors,[]);await page.close();
}
// Synthetic neighbouring downloads. The mock endpoint serves only the requested
// package's features in the requested tile, without touching an actual map file.
const landmarkMap={id:"a".repeat(64),name:"沿江区",credit:"沿江测试地图",mapsforge:true,min:0,max:21,bounds:[120.55,27.7,120.75,27.86]};
const landmarkView={width:393,height:790};
function visibleLandmarks(){
    return Array.from(document.querySelectorAll(".map-landmark .landmark-line")).filter(el=>{
        const r=el.getBoundingClientRect();
        return r.width>0 && r.height>0 && r.right>0 && r.bottom>0 && r.left<innerWidth && r.top<innerHeight &&
            getComputedStyle(el).visibility!=="hidden";
    }).map(el=>el.textContent.trim()).filter(Boolean);
}
async function assertLabelsSeparated(page){
    const collisions=await page.locator(".landmark-line").evaluateAll(labels=>{
        const rects=labels.map(el=>el.getBoundingClientRect());
        return labels.filter((el,i)=>{
            const a=rects[i];
            return rects.slice(0,i).some(b=>a.right>b.left && a.left<b.right && a.top<b.bottom && a.bottom>b.top);
        }).map(el=>el.textContent||"icon");
    });
    assert.deepEqual(collisions,[],"landmark text and icons should never overlap");
}
const vectorPlaces={poi:[
    [27.7825,120.649,{class:"park",name:"Riverside","name:zh":"沿江公園","name:zh-Hans":"沿江公园"}],
    [27.7813,120.649,{class:"park",name:"沿江公园"}],
    [27.7780,120.64945,{class:"hospital",name:"City Hospital","name:zh":"市医院"}],
    [27.7792,120.651,{class:"shop",subclass:"convenience",name:"滨江便利店"}],
    [27.7809,120.651,{class:"pharmacy",name:"云桥药房"}]
]};
async function expectLandmarks(page,...names){
    await page.waitForFunction(expected=>{
        const actual=Array.from(document.querySelectorAll(".landmark-text"),el=>el.textContent.trim());
        return actual.length===expected.length && expected.every(name=>actual.includes(name));
    },names,{timeout:5000}).catch(async error=>{
        throw new Error(`${error.message}: expected ${names}, saw ${await page.evaluate(visibleLandmarks)}`);
    });
    assert.deepEqual((await page.evaluate(visibleLandmarks)).sort(),names.sort());
}
async function morePlacesAtStreetLevel(browser){
    const poi=[
        [27.7813,120.64865,{class:"cafe",name:"拐角咖啡"}],
        [27.7813,120.64869,{class:"cafe",name:"拐角咖啡"}],
        [27.7781,120.65135,{class:"cafe",name:"拐角咖啡"}],
        [27.7804,120.65036,{class:"entrance",subclass:"subway_entrance",ref:"A"}],
        [27.7795,120.6487,{class:"restaurant",name:"胡桃里"}],
        [27.7798,120.6513,{class:"toilets",access:"private"}],
        [27.7816,120.6515,{class:"shop",name:"室内店",indoor:"1"}],
        [27.7826,120.651,{class:"drinking_water"}]
    ];
    const addresses=[[27.7796,120.6497,{housenumber:"166"},[[27.78045,120.64965]]]];
    const {page,errors}=await fixture(browser,"mode=draw&source=vector&theme=dark&lat=27.78&lon=120.65",{
        size:landmarkView,packs:[],vectorFixture:{poi,addresses}
    });
    const zoom=z=>page.evaluate(z=>testMap.setZoom(z,{animate:false}),z);
    await zoom(17);
    await expectLandmarks(page,"拐角咖啡","拐角咖啡","胡桃里","饮水点");
    await assertLabelsSeparated(page);
    const sizes=await page.evaluate(()=>["water","food"].map(k=>
        parseFloat(getComputedStyle(document.querySelector("."+k+" .landmark-text")).fontSize)));
    assert.ok(sizes[0]>sizes[1],"a drinking water point needs more emphasis than a shop");
    await zoom(18);
    await expectLandmarks(page,"A口");
    await zoom(19);
    await expectLandmarks(page,"A口","166","166");
    assert.equal(await page.locator(".number.text-only svg").count(),0);
    await zoom(17);
    await expectLandmarks(page,"拐角咖啡","拐角咖啡","胡桃里","饮水点");
    assert.deepEqual(errors,[]);await page.close();
}
async function respectFacilityAccess(browser){
    // The index retains access=customers or indoor=yes, even when both the
    // map file and the online source have dropped the restriction.
    const poi=[[27.781,120.649,{class:"toilets"}],[27.779,120.649,{class:"drinking_water"}]];
    const {page,state,errors}=await fixture(browser,"mode=draw&source=vector&priority=online&lat=27.78&lon=120.65",{
        size:landmarkView,packs:[landmarkMap],vectorFixture:{poi},
        landmarks:{[landmarkMap.id]:[[27.781,120.649,"卫生间","toilet",69],[27.779,120.649,"饮水点","water",88],
            [27.781,120.651,"沿江公厕","toilet",69],[27.779,120.651,"村口饮水点","water",88]]}
    });
    state.restricted=[[27.781009,120.649,"toilet"],[27.779,120.64901,"water"],[27.781,120.651,"water"]];
    await page.evaluate(()=>testMap.setZoom(17,{animate:false}));
    await expectLandmarks(page,"沿江公厕","村口饮水点");
    assert.ok(state.landmarkOverlays>0);
    await page.evaluate(()=>setMapPolicy("vector","offline",""));
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="沿江区");
    await expectLandmarks(page,"沿江公厕","村口饮水点");
    assert.deepEqual(errors,[]);await page.close();
}
async function localLabelAvoidance(browser){
    const lat=27.781,lon=120.651;
    const {page,state,errors}=await offlineFixture(browser,"mode=draw&priority=offline&lat=27.78&lon=120.65",{
        size:landmarkView,packs:[landmarkMap],landmarks:{[landmarkMap.id]:[[lat,lon,"桥边咖啡","coffee",40]]}
    });
    await expectLandmarks(page,"桥边咖啡");
    // Reserve the bitmap's actual caption space. The anchor is on a road name.
    state.printedLabels=(z,x,y)=>{
        const u=((lon+180)/360*2**z-x)*256,v=((1-Math.asinh(Math.tan(lat*Math.PI/180))/Math.PI)/2*2**z-y)*256;
        return u>=0&&u<256&&v>=0&&v<256?[[u-12,v-5,u+12,v+5]]:[];
    };
    await page.evaluate(()=>testMap.setZoom(17,{animate:false}));
    await expectLandmarks(page);
    await page.evaluate(()=>testMap.setZoom(16,{animate:false}));
    await expectLandmarks(page);
    state.printedLabels=null;
    await page.evaluate(()=>testMap.setZoom(17,{animate:false}));
    await expectLandmarks(page,"桥边咖啡");
    // A newly drawn line, even without a camera move, must update the layout.
    await page.evaluate(()=>setCourseOverlay([[[27.779,120.651],[27.783,120.651]]]));
    await expectLandmarks(page);
    await page.evaluate(()=>setCourseOverlay([]));
    await expectLandmarks(page,"桥边咖啡");
    assert.deepEqual(errors,[]);await page.close();
}
async function onlineLandmarks(browser){
    // Production styles must keep Chinese road labels alongside the DOM landmarks.
    for(const style of ["online-positron.json","online-dark.json"]){
        const {layers}=JSON.parse(fs.readFileSync(path.join(assets,style),"utf8"));
        const cities=layers.filter(l=>l["source-layer"]==="place" && /_city(?:_|$)/.test(l.id));
        assert.ok(cities.length && cities.every(l=>l.maxzoom<=14),"hide city names at street level in "+style);
        assert.ok(layers.some(l=>l.type==="symbol" && l["source-layer"]==="transportation_name" &&
            l.layout?.visibility!=="none" && JSON.stringify(l.layout?.["text-field"])?.includes("name:zh")),style);
    }
    const {page,state,errors}=await fixture(browser,"mode=draw&source=vector&priority=online&lat=27.78&lon=120.65",{
        size:landmarkView,packs:[],vectorFixture:vectorPlaces
    });
    await page.waitForFunction(()=>{
        const gl=Object.values(testMap._layers).find(l=>l.getMaplibreMap)?.getMaplibreMap();
        return gl?.isStyleLoaded() && gl.querySourceFeatures("openmaptiles",{sourceLayer:"poi"}).length>=5;
    },null,{timeout:8000});
    const names=["沿江公园","市医院","滨江便利店","云桥药房"];
    for(const z of [17,16,15,14,13,17]){
        await page.evaluate(z=>testMap.setZoom(z,{animate:false}),z);
        await expectLandmarks(page,...names.slice(0,z-13));
    }
    assert.equal(await page.locator(".landmark-body.shop svg path").count(),1);
    assert.equal(await page.locator(".landmark-body.health svg path").count(),2);
    for(const style of ["street","cycle"]){
        await page.evaluate(style=>setMapPolicy(style,"online",""),style);
        await page.locator("."+style+"-tiles .leaflet-tile-loaded").first().waitFor({timeout:5000});
        await expectLandmarks(page);
        await page.evaluate(()=>setMapPolicy("vector","online",""));
        await expectLandmarks(page,...names);
    }
    assert.deepEqual(state.landmarkKeys,[],"online labels must not need a downloaded pack");
    assert.deepEqual(errors,[]);await page.close();
}
async function landmarksAvoidStreetNames(browser){
    const {page,errors}=await fixture(browser,"mode=draw&source=vector&priority=online&lat=27.78&lon=120.65",{
        size:landmarkView,packs:[],vectorFixture:vectorPlaces
    });
    await page.evaluate(()=>testMap.setZoom(17,{animate:false}));
    await expectLandmarks(page,"沿江公园","市医院","滨江便利店","云桥药房");
    // Cover one side of the shop and both sides of each health icon. Keep real
    // tile decoding and layout, substituting only GL's glyph hit test.
    const roads=await page.evaluate(()=>{
        const gl=Object.values(testMap._layers).find(l=>l.getMaplibreMap).getMaplibreMap();
        const roads=Array.from(document.querySelectorAll(".landmark-body.health svg,.landmark-body.shop .landmark-line"),el=>{
            const {x,y,width,height}=el.getBoundingClientRect();
            return {left:x+width/2-14,right:x+width/2+14,top:y+height/2-6,bottom:y+height/2+6};
        });
        const query=gl.queryRenderedFeatures.bind(gl);
        gl.queryRenderedFeatures=(box,options)=>{
            if(!options?.layers?.includes("street-name"))return query(box,options);
            const [[left,top],[right,bottom]]=box;
            return roads.filter(r=>left<r.right && right>r.left && top<r.bottom && bottom>r.top);
        };
        testMap.fire("moveend");
        return roads;
    });
    await expectLandmarks(page,"沿江公园","市医院","滨江便利店");
    // A tile may finish loading between two browser calls and replace the
    // label nodes. Capture all the visible boxes from the same frame.
    const boxes=await page.locator(".landmark-line").evaluateAll(lines=>Object.fromEntries(
        lines.map(el=>[el.textContent,el.getBoundingClientRect().toJSON()])));
    for(const name of ["市医院","滨江便利店"]){
        assert.ok(boxes[name]?.width && boxes[name].height,name+" remains visible");
        const {x,y,width,height}=boxes[name];
        assert.ok(roads.every(r=>x+width<=r.left || x>=r.right || y+height<=r.top || y>=r.bottom),
            name+" moves clear of street names");
    }
    assert.deepEqual(errors,[]);await page.close();
}
async function mixedLandmarks(browser){
    // The offline pack ends inside a tile. Only its western points
    // should replace the vector labels; uncovered eastern points must remain.
    const west={...landmarkMap,bounds:[120.55,27.7,120.65,27.86]};
    const {page,state,errors}=await fixture(browser,"mode=draw&source=vector&priority=offline&theme=dark&lat=27.78&lon=120.65",{
        size:landmarkView,packs:[west],vectorFixture:vectorPlaces,
        landmarks:{[west.id]:[[27.7802,120.6486,"离线学校","school",90]]}
    });
    const combined=["沿江公园","市医院","离线学校","滨江便利店","云桥药房"];
    await page.evaluate(()=>testMap.setZoom(17,{animate:false}));
    await page.waitForFunction(()=>document.querySelector("#source").textContent.includes("混合"),null,{timeout:8000});
    await expectLandmarks(page,"离线学校","滨江便利店","云桥药房");
    const localCount=state.localTiles.length;
    await page.evaluate(()=>setMapPolicy("vector","online",""));
    await expectLandmarks(page,...combined);
    assert.ok(state.landmarkOverlays>0,"supplement online places with installed landmarks");
    assert.equal(state.localTiles.length,localCount,"supplementing places must not render more offline tiles");
    await page.evaluate(()=>setMapPolicy("vector","offline",""));
    await expectLandmarks(page,"离线学校","滨江便利店","云桥药房");
    // Completing offline coverage must also remove labels from the old vector map.
    state.packs=[landmarkMap];
    await page.evaluate(()=>refreshMapCatalog());
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="沿江区",null,{timeout:5000});
    await expectLandmarks(page,"离线学校");
    await page.evaluate(()=>setMapPolicy("vector","online",""));
    await expectLandmarks(page,...combined);
    assert.deepEqual(errors,[]);await page.close();
}
async function offlineLandmarks(browser){
    const west={...landmarkMap,id:"b".repeat(64),name:"江畔西区",bounds:[120.55,27.7,120.65,27.86]};
    const east={...landmarkMap,id:"c".repeat(64),name:"江畔东区",bounds:[120.65,27.7,120.75,27.86]};
    const {page,state,errors}=await fixture(browser,"mode=full&source=street&priority=offline&pixels=512&theme=dark&region="+west.id,{
        packs:[west,east],size:landmarkView,routePoints:[[[27.777,120.65],[27.783,120.65]]],
        landmarks:{
            // Two exports of the same park straddle the z17 x-tile boundary.
            [west.id]:[[27.781,120.649,"云桥公园","park",90],[27.78103,120.6492,"云桥公园","park",80],
                // The western provider also knows a point outside its visible part of the shared tile.
                [27.781,120.6509,"旧东站","station",94]],
            [east.id]:[[27.779,120.651,"滨江中学","school",91]]
        }
    });
    await page.evaluate(()=>{testMap.stop();testMap.setView([27.78,120.65],17,{animate:false});});
    await page.waitForFunction(()=>document.querySelector("#source").textContent.includes("混合"));
    await page.waitForFunction(()=>document.querySelectorAll(".map-landmark").length>=2,null,{timeout:5000});
    await page.getByText("滨江中学",{exact:true}).first().waitFor({timeout:5000});
    assert.deepEqual((await page.evaluate(visibleLandmarks)).sort(),["云桥公园","滨江中学"],"nearby area and point labels must merge");
    // A WebView may accept SVG paint-order while drawing the HTML stroke over Chinese glyphs.
    const legibleLabels = await page.locator(".landmark-line").evaluateAll(lines => lines.map(line => {
        const style = getComputedStyle(line);
        return parseFloat(style.webkitTextStrokeWidth) === 0 && style.textShadow !== "none";
    }));
    assert.ok(legibleLabels.length >= 2 && legibleLabels.every(Boolean), "use shadow without masking landmark text");
    assert.ok(state.landmarkKeys.every(key=>/^[0-9a-f]{64}\/\d+\/\d+\/\d+$/.test(key)));
    assert.equal(state.onlineTiles,0);
    await page.evaluate(()=>setMapPolicy("street","online",""));
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="基础地图" &&
        !document.querySelector(".map-landmark"),null,{timeout:5000});
    assert.ok(state.onlineTiles>0);
    assert.deepEqual(errors,[]);await page.close();
}
async function landmarkClearOfCrosshair(browser){
    const {page,state,errors}=await fixture(browser,"mode=draw&priority=offline&lat=27.78&lon=120.65&pixels=512",{
        size:landmarkView,packs:[landmarkMap],landmarks:{[landmarkMap.id]:[[27.78,120.65,"沿江学校","school",79]]}
    });
    const label=page.locator(".landmark-line",{hasText:"沿江学校"});
    await label.waitFor({timeout:5000});
    assert.ok(await label.evaluate(node=>{
        const r=node.getBoundingClientRect(), y=innerHeight/2;
        return r.bottom<y-10 || r.top>y+10;
    }),"the selection point must stay visible even for a landmark at map centre");
    assert.equal(state.onlineTiles,0);
    assert.deepEqual(errors,[]);await page.close();
}
async function areaLandmarkDensity(browser){
    const rows=[];
    for(let i=-3;i<=3;i++)for(let j=-1;j<=1;j++){
        rows.push([27.78+i*.00078,120.65+j*.001,"书院"+rows.length,"building",40]);
    }
    rows.push([27.78,120.65,"市医院","health",99]);
    const {page,state,errors}=await offlineFixture(browser,"mode=area&pixels=768&pack="+landmarkMap.id,{
        size:landmarkView,packs:[landmarkMap],landmarks:{[landmarkMap.id]:rows}
    });
    await page.evaluate(()=>{testMap.stop();testMap.setView([27.78,120.65],17,{animate:false});});
    await page.getByText("市医院",{exact:true}).first().waitFor({timeout:5000});
    const names=await page.evaluate(visibleLandmarks);
    assert.ok(names.length>12,"available streets should not be lost to the old 12-name ceiling: "+names);
    await assertLabelsSeparated(page);
    assert.ok(!names.includes("书院10"),"a building must yield to the hospital at the same point");
    assert.equal(new Set(names).size,names.length);
    // The same road file can acquire a place index after its preview is already open.
    rows.push([27.78,120.65,"新地名","station",101]);
    state.packs=[{...landmarkMap,landmarks:2}];
    await page.evaluate(()=>window.refreshMapCatalog());
    await page.getByText("新地名",{exact:true}).first().waitFor({timeout:5000});
    assert.equal((await page.evaluate(visibleLandmarks)).includes("市医院"),false);
    rows.pop();
    state.packs=[landmarkMap];
    await page.evaluate(()=>window.refreshMapCatalog());
    await page.getByText("市医院",{exact:true}).first().waitFor({timeout:5000});
    await page.evaluate(()=>testMap.setZoom(13,{animate:false}));
    await page.waitForFunction(()=>!document.querySelector(".map-landmark"),null,{timeout:5000});
    // A region preview can finish loading while its WebView is in the background.
    await page.evaluate(()=>{testMap.setZoom(17,{animate:false});setHostActive(false);});
    await page.waitForFunction(()=>Object.values(testMap._layers).some(layer=>
        layer._tileZoom===17 && !layer._loading && layer._tiles && Object.values(layer._tiles)
            .some(t=>t.current && t.el.naturalWidth)));
    await page.evaluate(()=>setHostActive(true));
    assert.equal(await page.evaluate(()=>testMap.getZoom()),17);
    await page.getByText("市医院",{exact:true}).first().waitFor({timeout:5000});
    assert.equal(state.onlineTiles,0);
    assert.deepEqual(errors,[]);await page.close();
}
async function liveLandmarkHeading(browser){
    const rows=[[27.7793,120.6507,"沿江车站","station",98]];
    for(let i=-2;i<=2;i++)for(const j of [-1,1])
        rows.push([27.78+i*.00085,120.65+j*.0007,"绿地"+rows.length,"park",89]);
    const {page,state,errors}=await liveFixture(browser,{source:"street",region:landmarkMap.id,bearing:0,
        packs:[landmarkMap],track:[[Date.now(),1,1,27.78,120.65]],
        landmarks:{[landmarkMap.id]:rows}
    });
    await page.locator(".rider-dot").waitFor();
    const label=page.locator(".map-landmark .landmark-line",{hasText:"沿江车站"}).first();
    await label.waitFor({timeout:5000});
    await page.evaluate(()=>setRideDirection(true,true,180));
    await page.waitForFunction(()=>Math.abs(parseFloat(document.body.style.getPropertyValue("--map-turn")))===180);
    await label.waitFor({timeout:5000});
    const names=await page.evaluate(visibleLandmarks);
    assert.ok(names.includes("沿江车站"),"a station takes priority over nearby parks: "+names);
    await assertLabelsSeparated(page);
    assert.ok(await page.locator(".landmark-body.large").count()>=names.length);
    assert.ok(await label.evaluate(el=>{
        // Measure glyphs on screen: a 180° camera turn must not turn the text upside down.
        const tree=document.createTreeWalker(el,NodeFilter.SHOW_TEXT),r=new Range();
        let node;
        while((node=tree.nextNode()) && !node.textContent.includes("沿江车站")){}
        if(!node)return false;
        function glyph(i){r.setStart(node,i);r.setEnd(node,i+1);return r.getBoundingClientRect();}
        const a=glyph(0),b=glyph(node.length-1);
        return b.left>a.left && Math.abs(b.top-a.top)<2 && getComputedStyle(el).pointerEvents==="none";
    }),"landmark text stays upright and cannot intercept a map gesture");
    assert.equal(state.onlineTiles,0);
    assert.deepEqual(errors,[]);await page.close();
}
async function currentRoadMatch(){
    const scope={};
    require("node:vm").runInNewContext(fs.readFileSync(path.join(assets,"road-match.js"),"utf8"),{window:scope});
    const {current,read}=scope.rideRoadGeometry;
    const straight=["滨江路","primary",0,[-.002,0,.002,0]];
    const turn=["沿江街","secondary",0,[0,-.002,0,.002]];
    const parallel=["辅路","service",0,[-.002,.00006,.002,.00006]];
    const roads=[straight,turn];
    assert.equal(current(roads,[0,0],0,""),"滨江路");
    assert.equal(current(roads,[0,0],180,""),"滨江路");
    assert.equal(current(roads,[0,0],90,"滨江路"),"沿江街");
    assert.equal(current(roads,[0,0],null,""),"");
    assert.equal(current(roads,[0,0],null,"滨江路"),"滨江路");
    assert.equal(current([straight,parallel],[0,.00003],0,""),"");
    assert.equal(current([straight,parallel],[0,.00003],0,"滨江路"),"滨江路");
    assert.equal(current([straight,parallel],[0,.00006],0,"滨江路"),"辅路");
    assert.equal(current([straight,["","cycleway",0,parallel[3]]],[0,.00006],0,""),"");
    assert.equal(current([straight,["地下通道","footway",-1,straight[3]]],[0,0],0,""),"滨江路");
    assert.equal(current([["高速","motorway",1,straight[3]]],[0,0],0,""),"");
    assert.equal(current(roads,[.01,.01],0,"滨江路"),"");
    assert.equal(current(roads,null,90,"沿江街"),"");
    const parts=read({querySourceFeatures:()=>[{properties:{name:"Coastal Rd","name:zh":"滨海路",class:"primary"},
        geometry:{type:"MultiLineString",coordinates:[[[120,27],[120.01,27]],[[120.04,27],[120.05,27]]]}}]});
    assert.equal(current(parts,[27,120.004],90,""),"滨海路");
    assert.equal(current(parts,[27,120.02],90,""),"","do not bridge multipart gaps");
}
async function liveRoadLabels(browser){
    const roads=[["滨江路","primary",0,[27.778,120.65,27.783,120.65]],
        ["沿江街","secondary",0,[27.781,120.648,27.781,120.652]]];
    const {page,errors}=await liveFixture(browser,{region:landmarkMap.id,packs:[landmarkMap],
        bearing:0,liveStart:{roads},track:[[Date.now(),1,1,27.78,120.65]]});
    const badge=page.locator(".ride-road-name");
    await badge.waitFor({timeout:4000});
    assert.equal(await badge.textContent(),"滨江路");
    await page.evaluate(()=>setCourseOverlay([[[27.78,120.65],[27.781,120.65],[27.781,120.652]]]));
    await page.waitForFunction(()=>document.querySelector(".ride-road-cross")?.textContent==="沿江街");
    assert.equal(await page.locator(".ride-road-cross",{hasText:"滨江路"}).count(),0);
    await page.evaluate(()=>setLiveMapState(true,true,true));
    await badge.waitFor({state:"hidden",timeout:2000});
    await page.locator(".ride-road-cross",{hasText:"滨江路"}).waitFor({timeout:3000});
    await page.evaluate(()=>setLiveMapState(true,false,false));
    await badge.waitFor({timeout:2000});
    await page.evaluate(()=>setRideDirection(false,true,0,null,false));
    await badge.waitFor({state:"hidden",timeout:2000});
    await page.evaluate(()=>setRideDirection(false,true,0,null,true));
    await badge.waitFor({timeout:2000});
    await page.evaluate(()=>setHostActive(false));
    await badge.waitFor({state:"hidden",timeout:2000});
    assert.deepEqual(errors,[]);await page.close();
}
async function navigationLabelsStayClear(browser){
    // The labels rotate in the opposite direction to the map. Compare the
    // actual glyph boxes to the projected path, not just the unrotated anchors.
    const poi=[];
    for(let i=-3;i<=3;i++)for(let j=-3;j<=3;j++){
        poi.push([27.78+i*.0009,120.65+j*.0009,{class:["park","bus_stop","cafe","convenience"][poi.length%4],name:"沿江"+poi.length}]);
    }
    for(const [theme,width,height] of [["light",393,790],["dark",816,412]]){
        const {page,errors}=await liveFixture(browser,{offline:false,packs:[],region:"",bearing:0,
            size:{width,height},theme,vectorFixture:{poi},track:[[Date.now(),1,1,27.78,120.65]]});
        await page.locator(".rider-dot").waitFor();
        await page.evaluate(()=>setCourseOverlay([[[27.775,120.65],[27.785,120.65]]]));
        await page.locator(".landmark-text").first().waitFor();
        for(const angle of [0,43,180,270]){
            await page.evaluate(a=>setRideDirection(true,true,a),angle);
            await page.waitForFunction(a=>Math.abs((parseFloat(document.body.style.getPropertyValue("--map-turn")||"0")+a)%360)<.01,angle);
            await page.evaluate(()=>new Promise(resolve=>testMap.fire("moveend") && requestAnimationFrame(()=>requestAnimationFrame(()=>resolve(true)))));
            await assertLabelsSeparated(page);
            const layout=await page.evaluate(()=>{
                const path=document.querySelector(".leaflet-courseLines-pane path");
                const pts=[],matrix=path.getScreenCTM();
                for(let i=0;i<path.getTotalLength();i+=3)pts.push(path.getPointAtLength(i).matrixTransform(matrix));
                const rider=document.querySelector(".rider-dot").getBoundingClientRect();
                const labels=Array.from(document.querySelectorAll(".landmark-line"),l=>l.getBoundingClientRect());
                return {path:pts.length,labels:labels.length,overlap:labels.some(r=>
                    r.left<rider.right && r.right>rider.left && r.top<rider.bottom && r.bottom>rider.top ||
                    pts.some(p=>p.x>r.left-4 && p.x<r.right+4 && p.y>r.top-4 && p.y<r.bottom+4))};
            });
            assert.ok(layout.labels && layout.path && !layout.overlap,JSON.stringify({theme,angle,layout}));
        }
        assert.deepEqual(errors,[]);await page.close();
    }
}
async function offlineTileThemes(browser){
    for(const [mapsforge,theme] of [[true,"light"],[true,"dark"],[false,"dark"]]){
        const pack={...localPacks[1],mapsforge};
        const {page,state}=await fixture(browser,"mode=area&pack=lake&theme="+theme,{packs:[pack]});
        await page.waitForSelector(".leaflet-tile-loaded",{state:"attached"});
        const urls=await page.locator(".leaflet-tile-loaded").evaluateAll(tiles=>tiles.map(tile=>tile.src));
        const expected=mapsforge && theme==="dark"?"dark":null;
        assert.ok(urls.every(url=>new URL(url).pathname.startsWith("/map/tiles/lake/") &&
            new URL(url).searchParams.get("theme")===expected));
        assert.ok(urls.every(url=>new URL(url).searchParams.get("pixels")===(mapsforge?"256":null)));
        await page.evaluate(()=>{testMap.stop();testMap.setView(testMap.getBounds().getCenter(),16.25,{animate:false});});
        const view=await page.evaluate(()=>[testMap.getCenter().lat,testMap.getCenter().lng,testMap.getZoom()]);
        await page.evaluate(()=>window.setOfflineTilePixels(512));
        if(mapsforge) await page.waitForFunction(()=>Array.from(document.querySelectorAll(".leaflet-tile-loaded"))
            .some(tile=>new URL(tile.src).searchParams.get("pixels")==="512"));
        const updated=await page.locator(".leaflet-tile-loaded").evaluateAll(tiles=>tiles.map(tile=>tile.src));
        assert.ok(updated.every(url=>new URL(url).searchParams.get("pixels")===(mapsforge?"512":null) &&
            /^\/map\/tiles\/lake\/\d+\/\d+\/\d+$/.test(new URL(url).pathname)));
        assert.deepEqual(await page.evaluate(()=>[testMap.getCenter().lat,testMap.getCenter().lng,testMap.getZoom()]),view);
        if(!mapsforge)assert.deepEqual(state.landmarkKeys,[],"raster archives already contain their own labels");
        assert.equal(state.onlineTiles,0);
        await page.close();
    }
}
async function sheetAndPacks(browser){
    const {page,state,errors}=await offlineFixture(browser,"mode=full&source=offline&theme=dark");
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="西湖与周边");
    await page.waitForSelector(".leaflet-tile-loaded",{state:"attached"});
    await snapshot(page,"offline-route-dark");
    assert.equal(state.onlineTiles,0);
    await page.getByRole("button",{name:"选择地图图层"}).click();
    assert.deepEqual(await page.locator("#layerList h2").allTextContents(),["底图","叠加图层"]);
    const unavailable=page.getByRole("switch",{name:/地形阴影.*下载沿线高程后可用/});
    assert.equal(await unavailable.isDisabled(),true);
    assert.equal(await unavailable.getAttribute("aria-checked"),"false");
    assert.deepEqual(await page.locator(".base-group .details").evaluateAll(nodes=>nodes.map(n=>n.firstChild.textContent)),
        ["标准地图","骑行地图","基础地图"]);
    assert.equal(await page.locator(".base-group .swatch").evaluateAll(rows=>new Set(rows.map(r=>getComputedStyle(r).backgroundImage)).size),3);
    assert.match(await page.locator(".layer-row[aria-pressed=true]").textContent(),/标准地图/);
    await snapshot(page,"layer-menu-dark-320");
    await page.keyboard.press("Shift+Tab");
    assert.match(await page.evaluate(()=>document.activeElement.textContent),/基础地图/);
    await page.keyboard.press("Escape");
    assert.equal(await page.evaluate(()=>document.activeElement.id),"layers");
    const move=(lat,lon,zoom)=>page.evaluate(args=>testMap.setView([args[0],args[1]],args[2],{animate:false}),[lat,lon,zoom]);
    await move(0,-179.95,12);
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="跨日界线地区");
    await page.locator(".credit").first().click();
    assert.match(await page.locator("#creditText").innerText(),/日期变更线测试/);
    await page.getByRole("button",{name:"关闭",exact:true}).click();
    await move(34.6,111.4,15);
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("地图可能不完整"));
    assert.equal(await page.locator(".local-map-cell img").count(),0);
    await move(30.24,120.115,16);
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("部分区域缺少离线地图"));
    assert.equal(await page.locator("#source").innerText(),"底图");
    await page.getByRole("button",{name:"查看全程"}).click();
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="西湖与周边" && document.querySelector("#message").hidden);
    assert.deepEqual(state.persisted,[]);
    state.packs=[localPacks[0]];
    await page.getByRole("button",{name:"选择地图图层"}).click();
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("地图可能不完整"));
    assert.equal(await page.locator(".base-group button").count(),3);
    assert.equal(await page.locator("#roads").inputValue(),"vector");
    assert.equal(state.onlineTiles,0);
    assert.deepEqual(errors,[]);await page.close();
}
async function retryAndEmpty(browser){
    const {page,state,errors}=await fixture(browser,"mode=full&source=cycle&priority=online",{packs:[],noWebGL:true});
    await page.getByRole("button",{name:"选择地图图层",exact:true}).click();
    assert.equal(await page.locator(".base-group .layer-row").count(),3);
    state.failTiles=true;
    await page.getByRole("button",{name:/基础地图 街道与建筑/}).click();
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("在线底图暂不可用"));
    assert.match(await page.locator(".base-group [aria-pressed=true]").innerText(),/基础地图/);
    await page.getByRole("button",{name:"完成"}).click();
    state.failTiles=false;
    await page.getByRole("button",{name:"重试"}).click();
    await page.waitForFunction(()=>document.querySelector(".street-tiles .leaflet-tile-loaded") && document.querySelector("#message").hidden);
    await page.setViewportSize({width:280,height:230});
    await page.getByRole("button",{name:"选择地图图层"}).click();
    assert.equal(await page.locator("#layerList").evaluate(e=>e.scrollHeight>e.clientHeight),true);
    await page.getByRole("button",{name:/骑行地图 骑行路线与地形/}).click();
    await page.waitForSelector(".cycle-tiles .leaflet-tile-loaded",{state:"attached"});
    assert.deepEqual(state.persisted,["street","cycle"]);
    assert.deepEqual(errors,[]);await page.close();
}
async function liveHighDensityOverlays(browser){
    // Open the map after two hours of 1 Hz fixes. The last fix is in the seventh batch.
    const cursors=[],track=Array.from({length:7201},(_,i)=>[(i+1)*1000,i+1,1,30.245,120.145-(7200-i)*.00005]);
    const {page,errors}=await liveFixture(browser,{bearing:95,
        size:{width:412,height:924},deviceScaleFactor:2.625,touch:true,track,liveStart:{cursors}});
    await page.waitForSelector(".rider-dot.directed");
    assert.deepEqual(cursors.slice(0,7),[0,1200,2400,3600,4800,6000,7200]);
    assert.ok(await page.evaluate(()=>testMap.getCenter().distanceTo([30.245,120.145])<2),"centre on the latest fix");
    const detail=await page.evaluate(()=>{
        setCourseOverlay([[[30.245,120.145],[30.245,120.146],[30.246,120.146]]]);
        setGuidePoint([30.245,120.146]);
        const panes=[testMap.getPane("courseLines"),testMap.getPane("overlayPane")];
        const canvases=panes.flatMap(p=>Array.from(p.querySelectorAll("canvas")));
        return {initialTurn:window.testInitialTurn,pixels:canvases.reduce((total,c)=>total+c.width*c.height,0),
            paths:panes.map(p=>Array.from(p.querySelectorAll("svg path")).filter(el=>el.getTotalLength()>1).length)};
    });
    assert.equal(detail.pixels,0,"rotating map should avoid full-size overlay bitmaps "+JSON.stringify(detail));
    assert.equal(detail.initialTurn,"-95deg","use the known bearing before the first paint");
    assert.ok(detail.paths[0]===3 && detail.paths[1]>=3,"course, trace and turn point should all be visible "+JSON.stringify(detail));
    assert.deepEqual(errors,[]);await page.close();
}
async function liveMapStartup(browser){
    const size={width:393,height:800}, fix=()=>[[10000,1,1,30.244,120.144],[11000,2,1,30.245,120.145]];
    // A slow pack catalog must not delay the live trace or recenter it later.
    let releasePacks;
    const packs=new Promise(resolve=>{releasePacks=resolve;});
    const fast=await liveFixture(browser,{region:"seaside",size,track:fix(),packs:[],liveStart:{packs}});
    try {
        await fast.page.waitForSelector(".rider-dot",{timeout:3000});
        assert.equal(await fast.page.locator("#source").textContent(),"");
        assert.ok(await fast.page.evaluate(()=>testMap.getCenter().distanceTo([30.245,120.145])<2));
        // Installation completed before the first (empty) catalog reached the page.
        fast.state.packs=localPacks;
        await fast.page.evaluate(()=>window.refreshMapCatalog());
    } finally {releasePacks();}
    await fast.page.waitForSelector(".leaflet-tile-loaded",{state:"attached"});
    assert.ok(fast.state.localTiles.length>0);
    assert.ok(fast.state.localTiles.every(file=>file.startsWith("tiles/lake/")));
    assert.equal(fast.state.onlineTiles,0);
    assert.deepEqual(fast.errors,[]);await fast.page.close();

    // With a prompt fix the online layer must never fetch a default world view.
    const online=await liveFixture(browser,{offline:false,source:"street",size,track:fix()});
    await online.page.waitForSelector(".leaflet-tile-loaded",{state:"attached"});
    assert.ok(online.state.onlineUrls.length && online.state.onlineUrls.every(url=>/^\/1[78]\//.test(new URL(url).pathname)));
    assert.deepEqual(online.errors,[]);await online.page.close();

    const native=await liveFixture(browser,{offline:false,source:"street",bearing:95,size,track:fix()});
    await native.page.waitForSelector(".rider-dot.directed");
    assert.equal(await native.page.locator("#tools").isVisible(),false);
    const initial=await native.page.evaluate(()=>testMap.getSize().x);
    await native.page.evaluate(()=>{setLiveMapState(true,false,true);setRideDirection(true,true,95);});
    assert.equal(await native.page.evaluate(()=>testMap.getSize().x),initial);
    assert.equal(await native.page.locator("#tools").isVisible(),true);
    assert.deepEqual(native.errors,[]);await native.page.close();

    // A stalled local read still opens a browsable offline map. Once the user
    // has moved it, a late fix must wait for explicit recentering.
    let releaseTrack;
    const track=new Promise(resolve=>{releaseTrack=resolve;});
    const slow=await liveFixture(browser,{region:"seaside",size,track:fix(),liveStart:{track}});
    try {
        assert.ok(await slow.page.evaluate(()=>testMap.getCenter().distanceTo([37.5,116.5])<2));
        await slow.page.evaluate(()=>{
            testMap.fire("dragstart");testMap.setView([37.4,116.6],15,{animate:false});
        });
    } finally {releaseTrack();}
    await slow.page.waitForSelector(".rider-dot",{state:"attached"});
    assert.ok(await slow.page.evaluate(()=>testMap.getCenter().distanceTo([37.4,116.6])<2));
    await slow.page.evaluate(()=>setLiveMapState(true,false,false));
    assert.ok(await slow.page.evaluate(()=>testMap.getCenter().distanceTo([30.245,120.145])<2));
    assert.deepEqual(slow.errors,[]);await slow.page.close();

    const liveStart={failTrack:true};
    const retry=await liveFixture(browser,{size,track:fix(),liveStart});
    assert.equal(await retry.page.locator(".rider-dot").count(),0);
    await retry.page.evaluate(()=>setHostActive(false));
    liveStart.failTrack=false;
    await retry.page.evaluate(()=>setHostActive(true));
    await retry.page.waitForSelector(".rider-dot");
    assert.equal(retry.state.onlineTiles,0);
    assert.deepEqual(retry.errors,[]);await retry.page.close();
}
async function livePauseJoins(browser){
    // The last valid fix precedes an empty slot at the page boundary.
    const cursors=[],track=Array.from({length:1199},(_,i)=>[(i+1)*1000,i+1,1,30.245,i?120.145:120.1449]);
    track.push([1200000,1200,1],
        [1260000,1201,2,30.245,120.14505,1199],[1261000,1202,2,30.245,120.1451],
        [1262000,1203,3,30.245,120.146], // no approval
        [1263000,1204,4,30.245,120.14605,1202], // stale predecessor
        [1264000,1205,4,null],[1265000,1206,5,30.245,120.1461,1204], // invalid fix
        [1275000,1207,5,30.245,120.14615]); // signal loss in the same segment
    const {page,errors}=await liveFixture(browser,{track,liveStart:{cursors}});
    await page.waitForSelector(".rider-dot");
    assert.deepEqual(cursors.slice(0,2),[0,1200]);
    const paths=await page.evaluate(()=>{
        const lines=[];
        testMap.eachLayer(l=>{
            if(l instanceof L.Polyline && l.options.weight===4)lines.push(l.getLatLngs().map(p=>p.lng));
        });
        return lines;
    });
    assert.deepEqual(paths,[[120.1449,120.145,120.14505,120.1451],[120.146],[120.14605],[120.1461],[120.14615]]);
    assert.deepEqual(errors,[]);await page.close();
}
async function savedPauseJoins(browser){
    const runs=[[[30.245,120.144],[30.245,120.145]],[[30.245,120.1451],[30.245,120.146]]];
    const pauseLinks=[[runs[0][1],runs[1][0]]];
    const {page,errors}=await offlineFixture(browser,"mode=full&theme=dark&source=offline&pauseLinks=true",
        {routePoints:runs,pauseLinks});
    await page.waitForFunction(()=>{
        let n=0;testMap.eachLayer(l=>{if(l instanceof L.Polyline)n++;});return n>=6;
    });
    const strokes=await page.evaluate(()=>{
        const lines=[];
        testMap.eachLayer(l=>{
            if(l instanceof L.Polyline && l.options.weight===4)
                lines.push({color:l.options.color,dash:l.options.dashArray || null,
                    points:l.getLatLngs().flat().map(p=>[p.lat,p.lng])});
        });
        return lines;
    });
    assert.deepEqual(strokes,[...runs,...pauseLinks].map(points=>({color:"#b6d0a9",dash:null,points})));
    // At this latitude the recorded edges total ~192 m. Counting the visual join would reach ~202 m.
    await page.evaluate(()=>setTerrainClimbs([[196,200,"#EDB182"]],-1));
    assert.equal(await page.locator(".hill-number").count(),0);
    assert.deepEqual(errors,[]);await page.close();
}
async function liveAndCourse(browser){
    const {page,state,errors}=await liveFixture(browser,{region:""});
    await page.evaluate(()=>{testMap.fire("dragstart");testMap.setView([37.4,116.6],12,{animate:false});});
    state.track.push([10000,1,1,30.24,120.14],[11000,2,1,30.245,120.145]);
    await page.waitForSelector(".rider-dot",{state:"attached"});
    assert.ok((await page.evaluate(()=>testMap.getCenter().lat))>37);
    await page.waitForFunction(()=>document.querySelector("#source").textContent.startsWith("滨海地区"));
    await page.evaluate(()=>setLiveMapState(true,false,true));
    assert.equal(await page.locator("#follow").getAttribute("aria-pressed"),"true");
    assert.ok(Math.abs((await page.evaluate(()=>testMap.getCenter().lat))-30.245)<.001);
    await page.waitForFunction(()=>document.querySelector("#source").textContent.startsWith("西湖与周边"));
    await page.evaluate(()=>{setCourseOverlay([[[30.22,120.12],[30.23,120.13]],[[30.26,120.16],[30.27,120.17]]]);});
    const paths=()=>page.evaluate(()=>{
        const rows=[];testMap.eachLayer(l=>{if(l instanceof L.Polyline && l.options.renderer && l.options.renderer.options.pane==="courseLines")rows.push([l.getLatLngs().length,l.options.weight,l.options.dashArray || null]);});
        return rows;
    });
    assert.deepEqual(await paths(),[[2,12,null],[2,9,null],[2,6,null]]);
    await page.getByRole("button",{name:"查看全程"}).click();
    assert.equal(await page.evaluate(()=>testMap.getBounds().contains([30.22,120.12]) && testMap.getBounds().contains([30.27,120.17]) && testMap.getBounds().contains([30.245,120.145])),true);
    await page.waitForSelector(".leaflet-tile-loaded",{state:"attached"});
    await snapshot(page,"offline-course-light");
    await page.evaluate(()=>setCourseOverlay([]));assert.deepEqual(await paths(),[]);
    await page.evaluate(()=>setCourseOverlay([[[30.24,120.14],[30.25,120.15]]]));
    assert.deepEqual(await paths(),[[1,12,null],[1,9,null],[1,6,null]]);
    await page.evaluate(()=>{testMap.fire("dragstart");testMap.setView([37.4,116.6],12,{animate:false});setHostActive(false);setLiveMapState(true,false,false);setHostActive(true);});
    assert.ok(Math.abs((await page.evaluate(()=>testMap.getCenter().lat))-30.245)<.001);
    assert.equal(state.onlineTiles,0);assert.deepEqual(errors,[]);await page.close();
}
async function localRetryAndFallback(browser){
    const {page,state,errors}=await fixture(browser,"mode=full&source=vector",{failRoute:true,noWebGL:true});
    await page.waitForFunction(()=>document.querySelector("#status").textContent==="骑行路线未能载入");
    state.failRoute=false;
    await page.getByRole("button",{name:"重试"}).click();
    await page.waitForSelector(".route-pin",{state:"attached"});
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="基础地图");
    assert.deepEqual(state.persisted,[],"无 WebGL 临时使用栅格底图");
    await page.waitForSelector(".street-tiles .leaflet-tile-loaded",{state:"attached"});
    assert.deepEqual(errors,[]);await page.close();
}
async function dateLineRoutes(browser){
    const segments=[[[.1,-179.7],[.11,179.94]],[[.13,-180.14],[.15,-180.2]],[[.18,179.72]]];
    const {page,state,errors}=await offlineFixture(browser,"mode=full&source=offline",{routePoints:segments});
    const geometry=await page.evaluate(()=>{
        const spans=[];
        testMap.eachLayer(layer=>{
            if(layer instanceof L.Polyline){const b=layer.getBounds();spans.push(b.getEast()-b.getWest());}
        });
        return {center:testMap.getCenter().lng,zoom:testMap.getZoom(),spans};
    });
    assert.ok(Math.abs(geometry.center+180)<.5,geometry.center);
    assert.ok(geometry.zoom>7,geometry.zoom);
    assert.equal(geometry.spans.length,4); // two disconnected lines, each with its own casing
    assert.ok(geometry.spans.every(span=>span<.5));
    assert.equal(await page.locator(".route-pin").count(),2);
    await page.waitForFunction(()=>document.querySelector("#source").textContent.startsWith("跨日界线地区"));
    assert.equal(state.onlineTiles,0);assert.deepEqual(errors,[]);await page.close();
    const one=await offlineFixture(browser,"mode=full&source=offline",{routePoints:[[[.1,180.2]]]});
    assert.equal(await one.page.locator(".route-pin").count(),1);
    assert.ok(Math.abs((await one.page.evaluate(()=>testMap.getCenter().lng))-180.2)<.01);
    await one.page.close();
}
async function coursePackPreview(browser) {
    const {page,state,errors}=await fixture(browser,"mode=area&pack=lake&coursePreview=true&source=vector");
    assert.equal(await page.locator("#layers").isVisible(),false);
    await page.evaluate(()=>{setPreferredMapSource("cycle");window.chooseMapLayer("street");});
    await page.waitForFunction(()=>document.querySelector("#source").textContent.startsWith("西湖与周边"));
    assert.equal(state.onlineTiles,0);
    assert.deepEqual(state.persisted,[]);
    const path=[[30.237,120.136],[30.239,120.138]];
    await page.evaluate(p=>setCourseOverlay([p]),path);
    await page.getByRole("button",{name:"查看覆盖范围"}).click();
    assert.equal(await page.evaluate(p=>p.every(pt=>testMap.getBounds().contains(pt)),path),true);
    assert.equal(await page.evaluate(()=>testMap.getBounds().contains([30.270,120.169])),false);
    assert.deepEqual(errors,[]);
    await page.close();
}
async function optionalTerrainOverlay(browser){
    const terrainInfo={available:true,enabled:false};
    const {page,state,errors}=await offlineFixture(browser,"mode=full&source=pack-lake",{terrainInfo});
    assert.equal(state.shadeTiles,0);
    await page.getByRole("button",{name:"选择地图图层"}).click();
    const shade=page.getByRole("switch",{name:/地形阴影.*显示已下载区域的地形起伏/});
    await shade.click();
    await page.waitForFunction(()=>Array.from(document.querySelectorAll("img.leaflet-tile-loaded")).some(t=>t.src.includes("/terrain/12/")));
    assert.equal(terrainInfo.enabled,true);
    assert.equal(await shade.getAttribute("aria-checked"),"true");
    await shade.click();
    await page.waitForFunction(()=>!document.querySelector('img[src*="/terrain/12/"]'));
    assert.equal(await shade.getAttribute("aria-checked"),"false");
    await page.getByRole("button",{name:"完成"}).click();
    assert.ok(state.shadeTiles>0);
    assert.equal(state.onlineTiles,0);
    assert.deepEqual(errors,[]);await page.close();
    const preview=await offlineFixture(browser,"mode=terrain&source=pack-lake",{terrainInfo:{available:true,enabled:false}});
    await preview.page.waitForFunction(()=>Array.from(document.querySelectorAll("img.leaflet-tile-loaded")).some(t=>t.src.includes("/terrain/12/")));
    await preview.page.evaluate(()=>testMap.setZoom(12,{animate:false}));
    const borders=await preview.page.evaluate(()=>{const a=[];testMap.eachLayer(l=>{if(l instanceof L.Rectangle)a.push(l.options.dashArray);});return a;});
    assert.deepEqual(borders,[null,"5 4"]);assert.deepEqual(preview.errors,[]);await preview.page.close();
}
async function drawingWithoutGps(browser) {
    const {page,state,errors}=await offlineFixture(browser,"mode=draw&source=pack-lake");
    const first=await page.evaluate(()=>window.drawingCenter());
    assert.ok(Math.abs(first[0]-30.244)<.003 && Math.abs(first[1]-120.143)<.003);
    await page.evaluate(p=>setCourseOverlay([[p]]), first);
    assert.equal(await page.locator(".route-pin.start").count(),1);
    assert.equal(await page.locator(".route-pin.finish").count(),0);
    await page.evaluate(()=>testMap.panTo([30.25,120.15],{animate:false}));
    const next=await page.evaluate(()=>window.drawingCenter());
    assert.ok(Math.abs(next[0]-30.25)<.0001);
    // A requested endpoint may be previewed before a road leg exists.
    await page.evaluate(p=>window.setGuidePoint(p),next);
    assert.equal(await page.locator(".route-pin.finish").count(),0);
    const bend=[first[0],next[1]];
    await page.evaluate(path=>{window.setGuidePoint(null);setCourseOverlay([path]);},[first,bend,next]);
    const vertices=await page.evaluate(()=>{const sizes=[];testMap.eachLayer(l=>{if(l instanceof L.Polyline)sizes.push(l.getLatLngs().length);});return sizes;});
    assert.deepEqual(vertices,[3,3]);
    assert.equal(await page.locator(".route-pin.finish").count(),1);
    assert.deepEqual(await page.evaluate(()=>window.drawingCenter()),next);
    await page.getByRole("button",{name:"查看绘制路线"}).click();
    assert.ok(await page.evaluate(path=>path.every(p=>testMap.getBounds().contains(p)),[first,next]));
    await page.evaluate(p=>setCourseOverlay([[p]]),first);
    assert.equal(await page.locator(".route-pin.finish").count(),0);
    await page.evaluate(()=>setCourseOverlay([]));
    assert.equal(await page.locator(".route-pin").count(),0);
    await page.getByRole("button",{name:"回到绘制起始位置"}).click();
    assert.deepEqual(await page.evaluate(()=>window.drawingCenter()),first);
    assert.equal(state.onlineTiles,0);
    assert.deepEqual(errors,[]);
    await page.close();
}
async function editorMapGestures(browser) {
    for(const mode of ["draw","trim","full"]){
        const {page,state,errors}=await offlineFixture(browser,"mode="+mode+"&source=pack-lake",
            {touch:true,size:{width:360,height:230}});
        const cdp=await page.context().newCDPSession(page);
        const touch=(type,points)=>cdp.send("Input.dispatchTouchEvent",{type,
            touchPoints:points.map(([x,y],id)=>({x,y,id,radiusX:5,radiusY:5}))});
        const camera=()=>page.evaluate(()=>[testMap.getCenter().lat,testMap.getCenter().lng,testMap.getZoom()]);
        if(mode==="trim"){
            await page.evaluate(()=>setTrimRange(.5,1.5,true));
            await page.waitForSelector(".route-pin.finish",{state:"attached"});
        }
        const original=await camera();
        await touch("touchStart",[[70,80]]);
        for(const x of [85,105,125,145,170])await touch("touchMove",[[x,80]]);
        await touch("touchEnd",[]);
        await page.waitForFunction(lon=>Math.abs(testMap.getCenter().lng-lon)>.0001,original[1]);
        await page.evaluate(()=>testMap.stop());
        const moved=await camera();
        await touch("touchStart",[[112,85],[152,85]]);
        for(const width of [23,26,32,39,49,60])await touch("touchMove",[[132-width,85],[132+width,85]]);
        await touch("touchEnd",[]);
        await page.waitForFunction(z=>testMap.getZoom()>z+.5,moved[2]);
        const enlarged=await camera();
        // A background/resume cycle must not reset a rider's manual inspection.
        await page.evaluate(()=>{setHostActive(false);setHostActive(true);});
        assert.deepEqual(await camera(),enlarged,mode);
        assert.equal(await page.locator(".leaflet-control-zoom").count(),0,mode);
        if(mode==="draw"){
            const p=await page.evaluate(()=>drawingCenter());
            assert.ok(p.every((value,i)=>Math.abs(value-enlarged[i])<.000001));
            const sketch=[p,[p[0]+.005,p[1]+.01]];
            await page.evaluate(line=>setCourseOverlay([line]),sketch);
            await page.getByRole("button",{name:"查看绘制路线"}).click();
            await page.waitForFunction(line=>line.every(point=>testMap.getBounds().contains(point)),sketch,{timeout:2500});
        } else if(mode==="trim"){
            await page.getByRole("button",{name:"查看所选路线"}).click();
            await page.waitForFunction(z=>testMap.getZoom()===z,original[2]);
            assert.deepEqual(await camera(),original);
            await page.evaluate(()=>setTrimRange(.25,.5,false));
            await page.waitForFunction(()=>document.querySelector(".route-pin.finish") &&
                Array.from(Object.values(testMap._layers)).some(l=>l instanceof L.Marker && Math.abs(l.getLatLng().lat-30.242)<.000001));
            assert.deepEqual(await camera(),original);
            await page.evaluate(()=>setTrimRange(.25,.5,true));
            await page.waitForFunction(z=>testMap.getZoom()>z,original[2]);
        } else {
            await page.getByRole("button",{name:"查看全程"}).click();
            await page.waitForFunction(z=>testMap.getZoom()===z,original[2]);
            assert.deepEqual(await camera(),original);
        }
        const beforeButtons=await camera();
        await page.getByRole("button",{name:"放大地图",exact:true}).focus();
        await page.keyboard.press("Enter");
        await page.waitForFunction(z=>testMap.getZoom()>z && !testMap._animatingZoom,beforeButtons[2]);
        await page.getByRole("button",{name:"缩小地图",exact:true}).focus();
        await page.keyboard.press("Enter");
        await page.waitForFunction(z=>testMap.getZoom()===z && !testMap._animatingZoom,beforeButtons[2]);
        assert.equal(state.onlineTiles,0);
        assert.deepEqual(errors,[]);
        await page.close();
    }
    const {page}=await offlineFixture(browser,"mode=preview&source=pack-lake");
    await page.evaluate(()=>setMapBrowsing(true));
    assert.deepEqual(await page.evaluate(()=>[testMap.dragging.enabled(),testMap.touchZoom.enabled()]),[false,false]);
    await page.close();
}
async function nativePickerOpensWithoutRegionData(browser){
    const {page}=await offlineFixture(browser,"mode=full&layerPicker=native&source=pack-lake");
    assert.equal(await page.locator("#roads").inputValue(),"vector");
    const [request]=await Promise.all([page.waitForRequest(req=>new URL(req.url()).pathname==="/map/open-layers"),
        page.locator("#layers").click()]);
    assert.equal(new URL(request.url()).searchParams.get("covered"),"lake");
    await page.close();
}
async function layerChoicesAcrossMapScreens(browser){
    // Live uses the native picker, exercised by directLiveNavigation and rideHeadingAndRotatedGestures.
    for(const mode of ["full","replay","draw","trim","terrain"]){
        const {page,state,errors}=await offlineFixture(browser,"mode="+mode+"&source=pack-lake",{
            terrainInfo:{available:true,enabled:false}
        });
        await page.evaluate(()=>setMapBrowsing(true));
        await page.getByRole("button",{name:"选择地图图层"}).click();
        const title=page.locator("#layerList h2");
        assert.deepEqual(await title.allTextContents(),["底图","叠加图层"],mode);
        const terrainPreview=mode==="terrain";
        const shade=page.getByRole("switch",{name:terrainPreview?/地形阴影.*沿线地形预览中始终显示/:/地形阴影.*显示已下载区域的地形起伏/});
        assert.equal(await shade.isDisabled(),terrainPreview,mode);
        assert.equal(await shade.getAttribute("aria-checked"),String(terrainPreview),mode);
        const rows=page.locator(".base-group .details");
        assert.deepEqual(await rows.evaluateAll(items=>items.map(r=>r.firstChild.textContent)),["标准地图","骑行地图","基础地图"],mode);
        assert.match(await page.locator(".base-group [aria-pressed=true]").innerText(),/标准地图/,mode);
        assert.equal(await page.getByRole("button",{name:/全市|西湖与周边|滨海地区|跨日界线地区/}).count(),0,mode);
        assert.equal(state.onlineTiles,0,mode);
        assert.deepEqual(errors,[],mode);
        await page.close();
    }
}
async function preferredRegionOnlyWinsWhereItHasCoverage(browser){
    const wider={...localPacks[1],id:"city",name:"全市",bounds:[120.0,30.0,120.3,30.4]};
    const {page,state,errors}=await offlineFixture(browser,"mode=full&source=pack-lake",{packs:[wider,...localPacks]});
    await page.waitForFunction(()=>document.querySelector("#source").textContent.startsWith("西湖与周边"));
    await page.getByRole("button",{name:"选择地图图层"}).click();
    assert.match(await page.locator(".layer-row[aria-pressed=true]").textContent(),/标准地图/);
    assert.equal(await page.getByRole("button",{name:/全市|西湖与周边|滨海地区/}).count(),0);
    await page.getByRole("button",{name:"完成",exact:true}).click();
    for(const [lat,lng,pack] of [[30.3,120.21,wider],[30.24,120.14,localPacks[1]],[37.5,116.5,localPacks[0]],[30.24,120.14,localPacks[1]]]){
        await page.evaluate(args=>testMap.setView([args[0],args[1]],15,{animate:false}),[lat,lng]);
        await page.waitForFunction(({name,id})=>{
            const tiles=Array.from(document.querySelectorAll(".local-map-cell img"));
            return document.querySelector("#source").textContent===name && tiles.length>0 &&
                tiles.every(tile=>new URL(tile.src).pathname.startsWith("/map/tiles/"+id+"/"));
        },pack);
    }
    await page.evaluate(()=>setPreferredMapSource("pack-removed"));
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="全市");
    // Removing a preferred region selects another region with coverage without changing the online style.
    assert.equal(await page.locator("#roads").inputValue(),"vector");
    assert.deepEqual(state.persisted,[]);
    assert.equal(state.onlineTiles,0);
    assert.deepEqual(errors,[]);
    await page.close();
}
async function standaloneLayerChoicesStayOnMap(browser){
    const {page,errors}=await offlineFixture(browser,"mode=full&source=offline",{
        site:"http://standalone.test",terrainInfo:{available:true,enabled:false}
    });
    const initial=page.url();
    await page.getByRole("button",{name:"选择地图图层"}).click();
    await page.getByRole("button",{name:/基础地图 街道与建筑/}).click();
    const shade=page.getByRole("switch",{name:/地形阴影.*显示已下载区域的地形起伏/});
    await shade.click();
    assert.equal(await shade.getAttribute("aria-checked"),"true");
    await page.getByRole("button",{name:"完成"}).click();
    assert.equal(await page.locator("#layerSheet").isVisible(),false);
    const refresh=page.waitForResponse(response=>new URL(response.url()).pathname==="/map/terrain.json");
    await page.getByRole("button",{name:"选择地图图层"}).click();
    await refresh;
    assert.equal(await shade.getAttribute("aria-checked"),"true");
    assert.match(await page.locator(".base-group [aria-pressed=true]").innerText(),/基础地图/);
    assert.equal(page.url(),initial);
    assert.deepEqual(errors,[]);
    await page.close();
}
async function trimMapPicks(browser){
    const size={width:380,height:260},query="mode=trim&layerPicker=native&source=pack-lake";
    // A dense outbound pass and a single long GPX edge on the way back.
    const routePoints=[[120.143,120.14498,120.145,120.14502,120.147,120.143].map(lng=>[30.245,lng])];
    const {page,state,errors}=await offlineFixture(browser,query,{routePoints,size,touch:true});
    const camera=()=>page.evaluate(()=>[testMap.getCenter().lat,testMap.getCenter().lng,testMap.getZoom()]);
    await page.evaluate(()=>{setMapBrowsing(true);setTrimRange(0,5,true);});
    await page.waitForSelector(".route-pin.finish",{state:"attached"});
    assert.equal(await page.locator(".route-pin.start span").textContent(),"起");
    assert.equal(await page.locator(".route-pin.finish span").textContent(),"终");
    await page.evaluate(()=>setTrimRange(0,5,false,2,1));
    await page.waitForFunction(()=>testMap.getZoom()>=17 && testMap.getCenter().distanceTo([30.245,120.145])<2);
    await page.evaluate(()=>testMap.setZoom(18,{animate:false}));
    const original=await camera();
    await page.touchscreen.tap(190,130);
    await page.waitForTimeout(450);
    assert.equal(state.trimPicks.length,1);
    const hits=state.trimPicks[0];
    assert.equal(hits.length,2,"one choice per visit, not per nearby vertex");
    assert.ok(Math.abs(hits[0]-2)<.4 && Math.abs(hits[1]-4.5)<.005,JSON.stringify(hits));
    await page.evaluate(i=>setTrimRange(i,5,false,i,1),hits[0]);
    await page.waitForFunction(()=>Object.values(testMap._layers).some(l=>l instanceof L.Marker &&
        Math.abs(l.getLatLng().lng-120.145)<.00002));
    assert.deepEqual(await camera(),original,"picking must preserve a manually enlarged view");
    await page.touchscreen.tap(190,60);
    await page.waitForFunction(()=>document.querySelector("#status").textContent==="请点在路线实线上");
    await page.mouse.move(190,130);await page.mouse.down();
    await page.mouse.move(260,130,{steps:12});await page.mouse.up();
    await page.waitForTimeout(420);
    assert.ok(await page.locator("#message").isHidden());
    await page.evaluate(()=>{testMap.stop();testMap.setView([30.245,120.145],17,{animate:false});});
    await page.touchscreen.tap(190,130);await page.touchscreen.tap(190,130);
    await page.waitForFunction(()=>testMap.getZoom()>17 && !testMap._animatingZoom,null,{timeout:3000});
    await page.waitForTimeout(420);
    assert.equal(state.trimPicks.length,1,"miss, pan and double-tap zoom must not set an endpoint");
    await page.evaluate(()=>setTrimRange(2,4.75,false,4.75,2));
    await page.waitForFunction(()=>testMap.getCenter().distanceTo([30.245,120.144])<2);
    assert.ok((await camera())[2]>=18,"refocusing must not zoom out");
    await page.evaluate(()=>setTrimRange(0,5,true,null,2));
    await page.waitForFunction(()=>testMap.getZoom()<18);
    // The next-stop picker reuses the hit-test but marks only the selected visit.
    await page.evaluate(()=>setTrimRange(0,5,false,null,0,true));
    await page.waitForFunction(()=>!document.querySelector(".route-pin"));
    await page.evaluate(()=>setTrimRange(0,5,false,4.75,1,true));
    await page.waitForFunction(()=>testMap.getCenter().distanceTo([30.245,120.144])<2);
    assert.equal(await page.locator(".route-pin span").textContent(),"站");
    await page.evaluate(()=>setTrimRange(0,5,false,2,1,true));
    await page.waitForFunction(()=>Object.values(testMap._layers).some(l=>l instanceof L.Marker &&
        l.getLatLng().distanceTo([30.245,120.145])<2));
    assert.equal(await page.locator(".route-pin").count(),1);
    await page.evaluate(()=>setTrimRange(0,5,true));
    await page.waitForFunction(()=>document.querySelectorAll(".route-pin").length===2);
    assert.equal(await page.locator(".route-pin.finish span").textContent(),"终");
    assert.deepEqual(errors,[]);await page.close();

    const runs=[Array.from({length:8},(_,i)=>[30.245,i%2?120.145:120.143]),[[30.245,120.14524],[30.245,120.147]]];
    const dark=await offlineFixture(browser,query+"&theme=dark",{routePoints:runs,size,touch:true});
    await dark.page.evaluate(()=>{setMapBrowsing(true);setTrimRange(0,9,false,.5,1);});
    await dark.page.waitForFunction(()=>testMap.getCenter().distanceTo([30.245,120.144])<2);
    await dark.page.touchscreen.tap(190,130);
    await dark.page.waitForTimeout(450);
    assert.equal(dark.state.trimPicks[0].length,5);
    assert.ok(dark.state.trimPicks[0].every((v,i,a)=>!i || a[i-1]<v));
    await dark.page.evaluate(()=>testMap.setView([30.245,120.14512],18,{animate:false}));
    await dark.page.touchscreen.tap(190,130);
    await dark.page.waitForFunction(()=>document.querySelector("#status").textContent==="请点在路线实线上");
    assert.equal(dark.state.trimPicks.length,1,"the dashed pause gap is not selectable");
    assert.ok(await dark.page.evaluate(()=>Object.values(testMap._layers).some(l=>l instanceof L.Polyline &&
        l.options.color==="#91d7ac" && !l.options.dashArray)));
    await dark.page.evaluate(()=>setTrimRange(0,9,false,8.5,2,true));
    await dark.page.waitForFunction(()=>testMap.getCenter().distanceTo([30.245,120.14612])<2);
    assert.equal(await dark.page.locator(".route-pin span").textContent(),"站");
    assert.deepEqual(dark.errors,[]);await dark.page.close();
}
async function trimAcrossRecordedPause(browser){
    const routePoints=[[[30.24,120.14],[30.24,120.141]],[[30.24,120.1412],[30.24,120.1422]]];
    const {page,errors}=await offlineFixture(browser,"mode=trim&source=pack-lake",{routePoints});
    await page.evaluate(()=>setTrimRange(.25,2.75,true));
    await page.waitForSelector(".route-pin.finish",{state:"attached"});
    const lines=()=>page.evaluate(()=>{
        const paths={};
        testMap.eachLayer(l=>{
            if(l instanceof L.Polyline && (l.options.color==="#306b50" || l.options.dashArray==="3 6"))
                paths[l.options.color]=l.getLatLngs().map(row=>Array.isArray(row)?row.map(x=>x.lng):row.lng);
        });
        return paths;
    });
    const geom=await lines();
    assert.deepEqual(geom["#788681"],[120.141,120.1412]);
    assert.equal(geom["#306b50"].length,2);
    assert.ok(Math.abs(geom["#306b50"][0][0]-120.14025)<1e-8);
    assert.ok(Math.abs(geom["#306b50"][1][1]-120.14195)<1e-8);
    await page.evaluate(()=>setTrimRange(2,2.5,true));
    await page.waitForFunction(()=>Object.values(testMap._layers).some(l=>l instanceof L.Polyline &&
        l.options.color==="#306b50" && l.getLatLngs().length===1));
    assert.equal((await lines())["#306b50"][0][0],120.1412);
    await page.evaluate(()=>setTrimRange(0,3,false,2.5,0,true));
    await page.waitForFunction(()=>document.querySelector(".route-pin span")?.textContent==="站");
    assert.equal((await lines())["#788681"],undefined,"a whole GPX must not invent a road across an unknown gap");
    assert.equal((await lines())["#306b50"].length,2);
    await page.evaluate(()=>setTrimRange(0,3,true,null,0,false));
    await page.waitForSelector(".route-pin.start");
    assert.deepEqual((await lines())["#788681"],[120.141,120.1412]);
    assert.deepEqual(errors,[]);
    await page.close();
}
async function numberedClimbsStayOnRecordedGeometry(browser){
    const runs=[[[30,120],[30,120.001],[30,120.002]],[[30.01,120.01],[30.011,120.01],[30.012,120.01]]];
    const {page,errors}=await offlineFixture(browser,"mode=full&theme=dark&source=offline",{routePoints:runs});
    await page.waitForSelector(".route-pin.finish",{state:"attached"});
    const inspect=()=>page.evaluate(()=>{
        const lines=[];
        testMap.eachLayer(l=>{if(l instanceof L.Polyline && ["#EDB182","#7CBDED"].includes(l.options.color)){
            lines.push({color:l.options.color,weight:l.options.weight,paths:l.getLatLngs().map(part=>part.map(p=>[p.lat,p.lng]))});
        }});return lines;
    });
    const ranges=[[30,130,"#EDB182"],[220,355,"#7CBDED"]];
    await page.evaluate(r=>setTerrainClimbs(r,1),ranges);
    const hasRouteGreen=()=>page.evaluate(()=>{
        let green=false;
        testMap.eachLayer(l=>{if(l instanceof L.Polyline && l.options.color==="#b6d0a9")green=true;});
        return green;
    });
    assert.ok(await hasRouteGreen(),"Unselected route sections keep the full-route green");
    assert.deepEqual(await page.locator(".hill-number").allTextContents(),["1","2"]);
    let selected=(await inspect()).find(l=>l.weight===7);
    assert.equal(selected.color,ranges[1][2]);
    assert.ok(selected.paths[0].every(p=>p[0]>30.01));
    assert.ok(await page.evaluate(()=>testMap.getBounds().contains([30.011,120.01])));
    await page.evaluate(r=>setTerrainClimbs(r,0),ranges);
    selected=(await inspect()).find(l=>l.weight===7);
    assert.equal(selected.color,ranges[0][2]);
    assert.ok(selected.paths[0].every(p=>p[0]===30));
    await page.evaluate(()=>setTerrainClimbs([], -1));
    assert.equal(await page.locator(".hill-number").count(),0);
    assert.equal((await inspect()).length,0);assert.deepEqual(errors,[]);await page.close();
}
async function cachedTerrainLibraryWithoutSavedCourses(browser){
    const {page,state,errors}=await offlineFixture(browser,"mode=terrain-library&source=offline",{
        routePoints:[],terrainInfo:{available:true,enabled:false},terrainCells:[[4095,2048,true],[0,2048,true]]});
    const includesBoth=()=>page.evaluate(()=>{
        const center=testMap.getCenter().lng;
        const wrap=lon=>lon+360*Math.round((center-lon)/360);
        return [179.95,-179.95].every(lon=>testMap.getBounds().contains([-.035,wrap(lon)])) && testMap.getZoom()>7;
    });
    await page.waitForFunction(()=>testMap.getZoom()>7);
    assert.ok(await includesBoth());
    await page.evaluate(()=>testMap.setView([30,120],12,{animate:false}));
    await page.getByRole("button",{name:"查看覆盖范围"}).click();
    assert.ok(await includesBoth());
    assert.equal(await page.locator(".route-pin").count(),0);
    assert.equal(state.onlineTiles,0);assert.deepEqual(errors,[]);await page.close();
    const empty=await offlineFixture(browser,"mode=terrain-library&source=offline",{routePoints:[],terrainCells:[]});
    await empty.page.waitForFunction(()=>document.querySelector("#status").textContent.includes("还没有沿线高程"));
    assert.equal(await empty.page.getByRole("button",{name:"查看覆盖范围"}).isDisabled(),true);
    await empty.page.close();
}
async function plannedCourseBeforeFirstFix(browser){
    const course=[[30.243,120.1445],[30.245,120.1455],[30.247,120.145]];
    for(const size of [{width:393,height:800},{width:872,height:342}]){
        const wide=size.width>size.height;
        const {page,state,errors}=await liveFixture(browser,{size,theme:wide?"light":"dark"});
        await page.evaluate(course=>setCourseOverlay([course]),course);
        await page.waitForFunction(()=>testMap.getZoom()>13,null,{timeout:4000});
        const points=await page.evaluate(course=>course.map(p=>testMap.latLngToContainerPoint(p)),course);
        for(const p of points) {
            assert.ok(p.x>=(wide?419:29) && p.x<=size.width-79,"course should clear side controls");
            assert.ok(p.y>=(wide?24:183) && p.y<=size.height-(wide?47:111),"course should clear native panels");
        }
        assert.equal(await page.locator(".rider-dot,.route-pin").count(),0,"a planned route is not a GPS fix");
        assert.equal(await page.locator("#follow").getAttribute("aria-pressed"),"true");
        state.track.push([Date.now(),1,1,30.249,120.15]);
        await page.evaluate(()=>{setRideDirection(true,true,90);setHostActive(true);});
        await page.waitForSelector(".rider-dot.directed");
        await page.waitForFunction(()=>parseFloat(document.body.style.getPropertyValue("--map-turn"))===-90);
        const compass=await page.locator("#mapNorth").boundingBox();
        assert.ok(compass && compass.width<=32 && compass.height<=40 &&
            (wide?compass.x>size.width-60:compass.x<20 && compass.y>=210 && compass.y+compass.height<size.height/2),
            "the compass should stay clear of the native guidance panel and the centre of the road");
        await page.evaluate(()=>setCourseOverlay([[[37.4,116.5],[37.45,116.55]]]));
        assert.ok(await page.evaluate(()=>testMap.getCenter().distanceTo([30.249,120.15])<2 && testMap.getZoom()===17.5));
        assert.deepEqual(errors,[]);await page.close();
    }
    const {page,errors}=await liveFixture(browser);
    await page.evaluate(()=>{testMap.fire("dragstart");testMap.setView([30.25,120.15],16,{animate:false});});
    assert.equal(await page.locator("#follow").getAttribute("aria-pressed"),"false");
    await page.evaluate(course=>setCourseOverlay([course]),course);
    assert.ok(await page.evaluate(()=>testMap.getCenter().distanceTo([30.25,120.15])<2 && testMap.getZoom()===16));
    assert.deepEqual(errors,[]);await page.close();
}
async function cancelOverviewBeforeFirstFix(browser){
    const {page,state,errors}=await liveFixture(browser,{size:{width:393,height:754}});
    await page.evaluate(()=>{testMap.setView([30.245,120.145],16,{animate:false});showRecordedOverview();});
    assert.equal(await page.locator("#follow").getAttribute("aria-pressed"),"false");
    assert.equal(await page.locator("#message").isVisible(),false,"the WebView must not duplicate native GPS hints while detached");
    await page.evaluate(()=>setLiveMapState(true,false,false));
    assert.equal(await page.locator("#message").isVisible(),false,"native guidance owns the GPS hint when following");
    state.track.push([10000,1,1,30.221,120.12],[11000,2,1,30.245,120.145]);
    await page.waitForSelector(".rider-dot",{state:"attached"});
    assert.equal(await page.locator("#follow").getAttribute("aria-pressed"),"true");
    assert.ok(Math.abs((await page.evaluate(()=>testMap.getCenter().lat))-30.245)<.001);
    assert.deepEqual(errors,[]);await page.close();
}
async function liveWarningClearsAttribution(browser){
    // GPS hints are native. An offline coverage warning still renders inside the WebView.
    const {page,state,errors}=await liveFixture(browser,{packs:[wideLake],localFailure:()=>true,
        track:[[Date.now(),1,1,30.245,120.145]]});
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("当前无网络"));
    assert.ok(await page.evaluate(()=>{
        const credit=document.querySelector(".leaflet-control-attribution");
        credit.textContent="OpenFreeMap · © OpenMapTiles · © OpenStreetMap contributors";
        const warning=document.querySelector("#message").getBoundingClientRect();
        const attribution=credit.getBoundingClientRect();
        return warning.height>0 && attribution.height>0 && warning.bottom<=attribution.top;
    }),"an offline warning must leave room for the map attribution");
    assert.equal(state.onlineTiles,0);assert.deepEqual(errors,[]);await page.close();
}
async function recordedOverviewExcludesDistantCourse(browser){
    const {page,state,errors}=await liveFixture(browser,{region:""});
    await page.evaluate(()=>{setCourseOverlay([[[37.4,116.5],[37.45,116.55]]]);showRecordedOverview();});
    state.track.push([10000,1,1,30.241,120.14],[11000,2,1,30.245,120.145]);
    await page.waitForSelector(".rider-dot",{state:"attached"});
    assert.deepEqual(await page.evaluate(()=>[testMap.getBounds().contains([30.241,120.14]),testMap.getBounds().contains([30.245,120.145]),testMap.getBounds().contains([37.45,116.55])]),[true,true,false]);
    assert.equal(await page.locator("#follow").getAttribute("aria-pressed"),"false");
    assert.equal(state.onlineTiles,0);assert.deepEqual(errors,[]);await page.close();
}
const wideLake={...localPacks[1],bounds:[119,29,122,32],min:4,max:20};
async function offlinePriorityUsesActualTilesAcrossPackages(browser){
    const second={...wideLake,id:"city",name:"城区",credit:"城区地图署名"};
    const {page,state,errors}=await fixture(browser,"mode=full&source=street&priority=offline&region=lake",{
        packs:[second,wideLake],localFailure:parts=>parts[1]==="lake" && Number(parts[3])%2===0 && "corrupt"
    });
    await page.waitForFunction(()=>document.querySelector("#source").textContent.includes("混合"));
    const providers=await page.locator(".local-map-cell img").evaluateAll(images=>new Set(images.map(i=>new URL(i.src).pathname.split("/")[3])).size);
    assert.equal(providers,2);assert.equal(state.onlineTiles,0);
    assert.match(await page.locator(".leaflet-control-attribution").innerText(),/西湖地区地图署名/);
    assert.match(await page.locator(".leaflet-control-attribution").innerText(),/城区地图署名/);
    await page.evaluate(()=>testMap.setView([35,110],13,{animate:false}));
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="基础地图");
    assert.ok(state.onlineTiles>0);assert.deepEqual(state.persisted,[]);
    await page.evaluate(()=>testMap.setView([30.243,120.138],15,{animate:false}));
    await page.waitForFunction(()=>document.querySelector("#source").textContent.includes("混合") && !document.querySelector(".street-tiles"));
    assert.deepEqual(errors,[]);await page.close();
}
async function rasterWeakNetworkFallbackAndRecovery(browser){
    for(const style of ["street","cycle"]){
        const {page,state,errors}=await fixture(browser,"mode=full&source="+style+"&priority=online",{packs:[wideLake],
            onlineFailure:style==="street"?"stall":true,clock:true});
        if(style==="street"){
            await page.waitForFunction(()=>document.querySelector(".street-tiles"));
            await page.clock.fastForward(9000);
        }
        await page.waitForFunction(()=>document.querySelector("#source").textContent==="西湖与周边");
        const failed=state.onlineTiles;
        await page.clock.fastForward(12000);
        assert.equal(state.onlineTiles,failed,"cooldown prevents repeated online requests");
        await page.evaluate(()=>setHostActive(false));await page.clock.fastForward(60000);
        assert.equal(state.onlineTiles,failed,"no background retry");
        state.failTiles=false;await page.evaluate(()=>{setHostActive(true);window.dispatchEvent(new Event("online"));});
        await page.waitForFunction(style=>document.querySelector("#source").textContent===(style==="street"?"基础地图":"骑行地图") &&
            !document.querySelector(".local-map-cell"),style);
        assert.deepEqual(state.persisted,[]);assert.deepEqual(errors,[]);await page.close();
    }
}
async function partialRasterFailuresKeepHealthyTilesAndRetryOnlyHoles(browser){
    const failure=u=>Number(u.pathname.split("/").at(-2))%2===0;
    const {page,state,errors}=await fixture(browser,"mode=full&source=street&priority=online",
        {packs:[],onlineFailure:failure,size:{width:720,height:420}});
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("在线底图暂不可用"));
    const healthy=await page.locator(".street-tiles img.leaflet-tile-loaded").evaluateAll(imgs=>imgs.filter(i=>i.naturalWidth>0).map(i=>i.src));
    assert.ok(healthy.length>0,"successful neighboring tiles survive a failed column");
    const counts=healthy.map(url=>state.onlineUrls.filter(item=>item===url).length);
    state.failTiles=false;
    await page.evaluate(()=>window.dispatchEvent(new Event("online")));
    await page.waitForFunction(()=>!document.querySelector("#status").textContent && Array.from(document.querySelectorAll(".street-tiles img")).every(i=>i.naturalWidth>0));
    assert.deepEqual(healthy.map(url=>state.onlineUrls.filter(item=>item===url).length),counts);
    assert.deepEqual(errors,[]);await page.close();
}
async function adjacentPackExtentsShareOneVisibleTile(browser){
    const a={...wideLake,id:"west",name:"西区",bounds:[119,29,120.142,32]};
    const b={...wideLake,id:"east",name:"东区",bounds:[120.142,29,122,32]};
    const {page,state,errors}=await fixture(browser,"mode=full&layerPicker=native&source=street&priority=offline&region=west",{packs:[a,b]});
    await page.evaluate(()=>testMap.setView([30.24,120.1421],15,{animate:false}));
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="东区 · 混合" &&
        Array.from(document.querySelectorAll(".local-map-cell")).some(el=>el.querySelector('img[src*="/west/"]') && el.querySelector('img[src*="/east/"]')));
    const [request]=await Promise.all([page.waitForRequest(q=>q.url().includes("/open-layers")),page.locator("#layers").click()]);
    const query=new URL(request.url()).searchParams;
    assert.equal(query.get("actual"),"pack-east");assert.equal(query.get("mixed"),"true");assert.equal(state.onlineTiles,0);
    assert.deepEqual(errors,[]);await page.close();
}
async function sharedAttributionOnceWhenOnlineFillsTheEdge(browser){
    const credit="© OpenStreetMap contributors";
    const {page,state,errors}=await fixture(browser,"mode=full&source=street&priority=offline",{
        packs:[{...wideLake,credit,bounds:[119,29,120.142,32]}]});
    await page.waitForFunction(()=>document.querySelector("#source").textContent.includes("混合"));
    assert.ok(state.onlineTiles>0);assert.equal((await page.locator(".leaflet-control-attribution").innerText()).split(credit).length-1,1);
    assert.deepEqual(errors,[]);await page.close();
}
async function partialVectorCoverageRecoversWithoutDiscardingPreferredStyle(browser,failure=true){
    const {page,state,errors}=await fixture(browser,"mode=full&source=vector&priority=online",{packs:[wideLake],vectorFixture:true,size:{width:800,height:420}});
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="标准地图");
    assert.ok(state.onlineSuccesses>0);
    state.failTiles=failure;
    await page.evaluate(()=>testMap.panBy([620,0],{animate:false}));
    await page.waitForFunction(()=>Array.from(document.querySelectorAll(".local-map-cell img")).some(el=>getComputedStyle(el).visibility!=="hidden"),
        null,{timeout:15000}).catch(async error=>{throw new Error(error.message+" "+JSON.stringify({errors,failed:state.onlineFailures,
            map:await page.evaluate(()=>{var gl=Object.values(testMap._layers).find(l=>l.getMaplibreMap)?.getMaplibreMap();
                return [document.querySelector("#source").textContent,document.querySelector("#status").textContent,
                    document.querySelectorAll(".local-map-cell").length,gl && Object.values(gl.style.sourceCaches.openmaptiles._tiles).map(t=>[t.tileID.key,t.state])];})}));});
    assert.ok(state.onlineFailures>0,"real vector source lost neighboring tiles");
    const before=state.onlineSuccesses;
    state.failTiles=false;await page.evaluate(()=>window.dispatchEvent(new Event("online")));
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="标准地图" && !document.querySelector(".local-map-cell"));
    assert.ok(state.onlineSuccesses>before,"recovery fetched PBF bytes instead of reparsing the failed worker tile");
    assert.deepEqual(errors,[]);assert.deepEqual(state.persisted,[]);await page.close();
}
async function emptyVector404CannotHideDownloadedRoads(browser){
    await partialVectorCoverageRecoversWithoutDiscardingPreferredStyle(browser,"notFound");
}
async function vectorOfflinePanAndReconnectDrawsRoadsAtRest(browser){
    const {page,state,errors}=await fixture(browser,"mode=full&source=vector&priority=online",{
        packs:[{...wideLake,bounds:[119,29,120.144,31]}],vectorFixture:true,size:{width:840,height:660}});
    const changeConnection=value=>page.evaluate(on=>{
        Object.defineProperty(navigator,"onLine",{configurable:true,get:()=>on});
        window.dispatchEvent(new Event(on?"online":"offline"));
    },value);
    const camera=()=>page.evaluate(()=>[testMap.getCenter().lat,testMap.getCenter().lng,testMap.getZoom()]);
    await page.evaluate(()=>testMap.setView([30.244,120.135],15,{animate:false}));
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="标准地图");
    await changeConnection(false);
    await page.evaluate(()=>testMap.panBy([75,0],{animate:false}));
    await page.waitForFunction(()=>document.querySelector("#source").textContent.startsWith("西湖与周边") &&
        Array.from(document.querySelectorAll(".local-map-cell img")).some(i=>getComputedStyle(i).visibility==="visible"));
    await page.evaluate(()=>testMap.panBy([693,0],{animate:false}));
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("当前无网络") &&
        !document.querySelector("#source").textContent.startsWith("西湖"));
    const stopped=await camera(),before=state.onlineSuccesses;
    assert.ok(state.blockedTiles>0,"offline pan really requested tiles through the Android temporary-failure endpoint");
    await changeConnection(true);
    await page.waitForFunction(()=>{
        const gl=Object.values(testMap._layers).find(l=>l.getMaplibreMap)?.getMaplibreMap();
        if(!gl || !gl.isStyleLoaded() || !gl.areTilesLoaded())return false;
        const end=gl.getCanvas().clientWidth,bottom=gl.getCanvas().clientHeight;
        return gl.queryRenderedFeatures([[end*.6,0],[end,bottom]],{layers:["line"]}).length>0 &&
            document.querySelector("#source").textContent==="标准地图";
    });
    // Read rendered pixels on the previously unseen side, independently of the source/status labels.
    const pixels=await page.evaluate(()=>new Promise(resolve=>{
        const gl=Object.values(testMap._layers).find(l=>l.getMaplibreMap).getMaplibreMap();
        gl.once("render",()=>{
            const gpu=gl.painter.context.gl,h=gpu.drawingBufferHeight,w=Math.floor(gpu.drawingBufferWidth*.3);
            const rgba=new Uint8Array(w*h*4);
            gpu.readPixels(gpu.drawingBufferWidth-w,0,w,h,gpu.RGBA,gpu.UNSIGNED_BYTE,rgba);
            let roads=0;
            for(let i=0;i<rgba.length;i+=4)if(rgba[i]>225 && rgba[i+1]<60 && rgba[i+2]<45)roads++;
            resolve(roads);
        });
        gl.triggerRepaint();
    }));
    assert.ok(state.onlineSuccesses>before && pixels>100,`restored PBF geometry must render in the new area (${pixels} road pixels)`);
    console.log(`  recovered with ${state.onlineSuccesses-before} PBF responses and ${pixels} rendered road pixels on the newly visited side`);
    assert.deepEqual(await camera(),stopped);assert.deepEqual(errors,[]);await page.close();
}
async function disconnectedWithoutUsableLocalTile(browser){
    const {page,state,errors}=await fixture(browser,"mode=full&layerPicker=native&source=cycle&priority=offline&region=lake",
        {packs:[wideLake],localFailure:()=>true,offline:true,size:{width:272,height:180},
            routePoints:[[[30.5678,114.374],[30.5682,114.379],[30.5673,114.382],[30.5642,114.383],[30.5612,114.391]]]});
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("当前无网络"));
    assert.match(await page.locator("#status").textContent(),/当前无网络，地图可能不完整/);
    assert.doesNotMatch(await page.locator("#source").textContent(),/西湖/);assert.equal(state.onlineTiles,0);
    await page.waitForSelector("#retry[data-reason='无网络']",{state:"visible"});
    const message=await page.locator("#message").boundingBox();
    assert.ok(message.height<=48 && message.width<=144 && message.y>90, JSON.stringify(message));
    assert.ok((await page.locator("#retry").boundingBox()).height>=44);
    await page.waitForSelector('[title="终点"]');
    const finish=await page.locator('[title="终点"]').first().boundingBox();
    const fit=await page.locator("#fit").boundingBox();
    assert.ok(finish.x+finish.width<fit.x || finish.y+finish.height<fit.y, JSON.stringify({finish,fit}));
    await page.setViewportSize({width:320,height:420});
    const [request]=await Promise.all([page.waitForRequest(q=>q.url().includes("/open-layers")),page.locator("#layers").click()]);
    const u=new URL(request.url());assert.equal(u.searchParams.get("covered"),"");assert.equal(u.searchParams.get("actual"),"");
    assert.deepEqual(errors,[]);await page.close();
}
async function navigationRiderPosition(browser){
    const {page,errors}=await liveFixture(browser,{region:"",
        size:{width:393,height:754},track:[[Date.now(),1,1,30.245,120.145]]});
    await page.waitForSelector(".rider-dot");
    const anchored=(x,y)=>page.waitForFunction(([x,y])=>{
        const r=document.querySelector(".rider-dot span").getBoundingClientRect();
        return Math.abs(r.x+r.width/2-innerWidth*x)<2 && Math.abs(r.y+r.height/2-innerHeight*y)<2;
    },[x,y],{timeout:3000});
    await anchored(.5,.65);
    await page.evaluate(()=>setRideDirection(true,true,90));
    await page.waitForFunction(()=>parseFloat(document.body.style.getPropertyValue("--map-turn"))===-90);
    await anchored(.5,.65);
    assert.ok(await page.evaluate(()=>{
        const p=testMap.latLngToContainerPoint([30.245,120.145]);
        const next=testMap.latLngToContainerPoint([30.245,120.14524]);
        return next.distanceTo(p)>31;
    }),"at 23 metres the next turn marker should clear the rider");
    await page.setViewportSize({width:872,height:342});
    await anchored(.65,.55);
    // Detaching the camera must leave the same geographic point under the rider's finger.
    await page.evaluate(()=>{testMap.fire("dragstart");setLiveMapState(true,true,false);});
    await anchored(.65,.55);
    assert.deepEqual(errors,[]);await page.close();
}
async function livePositionColors(browser){
    for(const theme of ["light","dark"]){
        const {page,state,errors}=await liveFixture(browser,{theme,clock:true,track:[[Date.now(),1,1,30.245,120.145]]});
        await page.waitForSelector(".rider-dot:not(.stale)");
        await page.evaluate(()=>setGuidePoint([30.245,120.1455]));
        // Sample the composite of the position symbol, Leaflet overlays and compass.
        async function verify(directed,stale){
            await page.waitForSelector(".rider-dot"+(directed?".directed":":not(.directed)")+(stale?".stale":":not(.stale)"));
            // Let the overlays and position marker settle before sampling.
            await page.clock.runFor(80);
            const png=await page.screenshot();
            const colors=await page.evaluate(async data=>{
                const img=new Image();
                img.src="data:image/png;base64,"+data;
                await img.decode();
                const canvas=document.createElement("canvas");
                canvas.width=img.width;canvas.height=img.height;
                const ctx=canvas.getContext("2d");
                ctx.drawImage(img,0,0);
                const pixel=(x,y)=>Array.from(ctx.getImageData(Math.round(x),Math.round(y),1,1).data).slice(0,3);
                const center=selector=>{
                    const r=document.querySelector(selector).getBoundingClientRect();
                    return pixel(r.x+r.width/2,r.y+r.height/2);
                };
                const turn=testMap.latLngToContainerPoint([30.245,120.1455]);
                const marker=getComputedStyle(document.querySelector(".rider-dot span"));
                return {rider:center(".rider-dot span"),turn:pixel(turn.x,turn.y),north:center("#mapNorth i"),
                    backdrop:marker.backgroundColor,halo:marker.boxShadow};
            },png.toString("base64"));
            const context=JSON.stringify({theme,directed,stale,colors});
            const [r,g,b]=colors.rider;
            if(stale)assert.ok(Math.max(r,g,b)-Math.min(r,g,b)<40 && r>85 && b<180,"expired position must be gray "+context);
            else assert.ok(b>175 && b>r+100 && b>g+45,"live position must be blue "+context);
            const [tr,tg,tb]=colors.turn;
            assert.ok(tr>215 && tg>65 && tg<160 && tg>tb+20,"turn point must stay orange "+context);
            if(directed){
                assert.equal(colors.backdrop,"rgba(0, 0, 0, 0)","the arrow should not cover the road with a disc");
                assert.equal(colors.halo,"none","the position halo belongs to the undirected dot only");
                const [nr,ng,nb]=colors.north;
                assert.ok(nr>190 && ng<110 && Math.abs(ng-nb)<15,"north pointer must stay red "+context);
            }
        }
        await verify(false,false);
        await page.clock.fastForward(7500);
        await verify(false,true);
        state.track.push([await page.evaluate(()=>Date.now()),2,1,30.245,120.145]);
        await page.evaluate(()=>{setRideDirection(false,true,90);setHostActive(true);});
        await verify(true,false);
        await page.clock.fastForward(7500);
        await verify(true,true);
        assert.deepEqual(errors,[]);await page.close();
    }
}
async function directLiveNavigation(browser){
    const {page,state,errors}=await liveFixture(browser,{touch:true,track:[[Date.now(),1,1,30.245,120.145]]});
    const set=(enabled,detached,tools)=>page.evaluate(p=>setLiveMapState(...p),[enabled,detached,tools]);
    const settled=angle=>page.waitForFunction(a=>!testMap._animatingZoom && parseFloat(document.body.style.getPropertyValue("--map-turn"))===a,angle,{timeout:3000});
    const events=async expected=>{
        await page.waitForTimeout(420);
        assert.deepEqual(state.liveEvents.splice(0),expected);
    };
    const point=(x,y)=>page.evaluate(([x,y])=>{
        const p=testMap.mouseEventToLatLng({clientX:x,clientY:y});return [p.lat,p.lng];
    },[x,y]);
    const near=(a,b)=>assert.ok(Math.hypot(a[0]-b[0],a[1]-b[1])<.00003,"gesture anchor "+a+" -> "+b);
    const cdp=await page.context().newCDPSession(page);
    const touch=(type,...points)=>cdp.send("Input.dispatchTouchEvent",{type,touchPoints:points.map(([x,y],id)=>({x,y,id}))});
    await page.waitForSelector(".rider-dot");
    await page.evaluate(()=>setRideDirection(true,true,90));
    await settled(-90);
    assert.equal(await page.locator("#follow,#layers,#fit").filter({visible:true}).count(),0);
    await page.evaluate(()=>{testMap.setZoom(16,{animate:false});testMap.setZoom(17.5,{animate:false});});
    await page.touchscreen.tap(95,265);
    await events(["live-tap"]);
    await set(true,false,true);
    const buttons=await page.locator("#layers,#fit").evaluateAll(nodes=>nodes.map(n=>{
        const r=n.getBoundingClientRect();return [r.width,r.height,innerWidth-r.right,innerHeight-r.bottom];
    }));
    assert.deepEqual(buttons,[[48,48,12,94],[48,48,12,40]]);
    assert.equal(await page.locator("#follow").isVisible(),false);
    await Promise.all([page.waitForRequest(r=>r.url().includes("open-layers")),page.locator("#layers").tap()]);
    await events([]);
    await set(true,false,false);
    await touch("touchStart",[110,270],[160,270]);
    await touch("touchEnd");
    await events([]);
    const anchor=await point(100,270);
    const detachRequest=page.waitForRequest(r=>new URL(r.url()).pathname==="/map/live-detached",{timeout:2500});
    await touch("touchStart",[100,270]);
    await touch("touchMove",[127,283]);
    await detachRequest;
    const beforeAck=await point(127,283);
    await set(true,true,false);
    near(beforeAck,await point(127,283));
    await touch("touchMove",[166,304]);
    await page.waitForTimeout(100);
    await touch("touchEnd");
    await events(["live-detached"]);
    near(anchor,await point(166,304));
    state.track.push([Date.now(),2,1,30.2452,120.1452]);
    await page.evaluate(()=>{setRideDirection(true,true,150);setHostActive(true);});
    await page.waitForFunction(()=>Object.values(testMap._layers).some(l=>l instanceof L.Marker && l.getLatLng().lat===30.2452));
    near(anchor,await point(166,304));
    await set(true,false,false);
    await settled(-150);
    const centered=()=>page.evaluate(()=>testMap.getCenter().distanceTo([30.2452,120.1452])<2 && testMap.getZoom()===17.5);
    assert.ok(await centered());
    const pinch=await point(135,300);
    await touch("touchStart",[110,300],[160,300]);
    for(const d of [31,39,46,50]){
        await touch("touchMove",[135-d,300],[135+d,300]);
        await page.waitForTimeout(32);
    }
    await touch("touchEnd");
    await events(["live-detached"]);
    await set(true,true,false);
    assert.ok(await page.evaluate(()=>testMap.getZoom()>18.2));
    near(pinch,await point(135,300));
    await set(true,false,false);
    assert.ok(await centered());
    await page.touchscreen.tap(150,300);
    await page.touchscreen.tap(150,300);
    await events(["live-detached"]);
    assert.ok(await page.evaluate(()=>testMap.getZoom()>18));
    await set(true,false,true);
    await page.locator("#fit").tap();
    await events(["live-detached"]);
    await set(true,false,false);
    await settled(-150);
    assert.ok(await centered());
    await set(false,false,true);
    await page.touchscreen.tap(125,300);
    await events([]);
    await page.evaluate(()=>{setRideDirection(true,true,150,18);setRideDirection(true,false,null,null);});
    await page.waitForTimeout(650);
    assert.ok(await centered(),"stopping cancels an upcoming scale change");
    await page.evaluate(()=>setRideDirection(true,true,150,18));
    await page.waitForFunction(()=>testMap.getZoom()===18 && !testMap._animatingZoom);
    await set(true,true,false);
    await page.evaluate(()=>{testMap.setZoom(15,{animate:false});setRideDirection(true,true,150,16.5);});
    await page.waitForTimeout(3700);
    assert.equal(await page.evaluate(()=>testMap.getZoom()),15,"a manual pan or zoom owns the viewport");
    await set(true,false,false);
    await page.waitForFunction(()=>testMap.getZoom()===16.5 && !testMap._animatingZoom);
    assert.ok(await page.evaluate(()=>testMap.getCenter().distanceTo([30.2452,120.1452])<2));
    assert.deepEqual(errors,[]);await page.close();
    const waiting=await liveFixture(browser);
    await waiting.page.evaluate(()=>setCourseOverlay([[[30.243,120.1445],[30.247,120.145]]]));
    await waiting.page.waitForFunction(()=>testMap.getZoom()>13);
    const detached=waiting.page.waitForRequest(r=>new URL(r.url()).pathname==="/map/live-detached",{timeout:2500});
    assert.ok(await waiting.page.evaluate(()=>{
        const center=testMap.getCenter(),zoom=testMap.getZoom();
        testMap.fire("dragstart");
        setLiveMapState(true,true,false);
        testMap.setView([30.251,120.16],16,{animate:false});
        setLiveMapState(true,false,false);
        return testMap.getZoom()===zoom && testMap.getCenter().distanceTo(center)<2 && !document.querySelector(".rider-dot");
    }),"before a GPS fix the recenter action restores the route preview");
    await detached;
    assert.deepEqual(waiting.errors,[]);await waiting.page.close();
}
async function rideHeadingAndRotatedGestures(browser){
    const ride=await liveFixture(browser,{offline:false,bearing:90,
        vectorFixture:true,touch:true,track:[[Date.now(),1,1,30.245,120.145]]});
    const {page,errors}=ride;
    const angle=()=>page.evaluate(()=>parseFloat(document.body.style.getPropertyValue("--map-turn")));
    const settled=a=>page.waitForFunction(value=>parseFloat(document.body.style.getPropertyValue("--map-turn"))===value,a);
    await page.waitForSelector(".rider-dot");
    await page.evaluate(()=>setLiveMapState(true,false,true));
    await settled(-90);
    await page.waitForFunction(()=>Object.values(testMap._layers).some(l=>l.getMaplibreMap && l.getMaplibreMap()?.getSource("openmaptiles")));
    await page.waitForFunction(()=>{
        const gl=Object.values(testMap._layers).find(l=>l.getMaplibreMap).getMaplibreMap();
        const point=[30.2457,120.1458], xy=gl.project([point[1],point[0]]);
        const mark=document.createElement("i");
        mark.style.cssText="position:absolute;width:0;height:0;left:"+xy.x+"px;top:"+xy.y+"px";
        gl.getCanvasContainer().appendChild(mark);
        const icon=L.marker(point,{icon:L.divIcon({className:"projection-probe",iconSize:[0,0],iconAnchor:[0,0]})}).addTo(testMap);
        const a=mark.getBoundingClientRect(),b=icon.getElement().getBoundingClientRect();
        mark.remove();icon.remove();
        window.vectorRenderingCheck={vector:[a.x,a.y],leaflet:[b.x,b.y]};
        return Math.hypot(a.x-b.x,a.y-b.y)<2;
    },null,{timeout:5000}).catch(async err=>{throw new Error(err.message+" "+JSON.stringify(await page.evaluate(()=>window.vectorRenderingCheck)));});
    assert.equal(await page.locator(".rider-dot.directed").count(),1);
    assert.equal(await page.locator("#mapNorth").isVisible(),true);
    const handle=await page.locator("#layers").boundingBox();
    const {width,height}=page.viewportSize();
    assert.ok(handle.x>=0 && handle.x+handle.width<=width && handle.y>=90 && handle.y+handle.height<=height-32);
    await Promise.all([page.waitForRequest(r=>new URL(r.url()).pathname==="/map/open-layers"),
        page.getByRole("button",{name:"选择地图图层"}).click()]);
    await page.evaluate(()=>{setMapPolicy("street","online","");closeNativeMapLayers();});
    await page.waitForSelector(".street-tiles .leaflet-tile-loaded",{state:"attached"});
    assert.equal(await angle(),-90);
    const pixel=(x,y)=>page.evaluate(([x,y])=>{
        const p=testMap.mouseEventToLatLng({clientX:x,clientY:y});return [p.lat,p.lng];
    },[x,y]);
    const before=await pixel(100,180);
    await page.mouse.move(100,180);await page.mouse.down();
    await page.mouse.move(160,210,{steps:10});await page.waitForTimeout(80);await page.mouse.up();
    const after=await pixel(160,210);
    assert.ok(Math.abs(before[0]-after[0])<.00004 && Math.abs(before[1]-after[1])<.00004,`drag anchor ${before} → ${after}`);
    assert.equal(await page.locator("#follow").getAttribute("aria-pressed"),"false");
    await page.evaluate(()=>setRideDirection(true,true,165));
    assert.equal(await angle(),-90,"browsing keeps the map still while the rider turns");
    const anchor=await pixel(125,145),zoom=await page.evaluate(()=>testMap.getZoom());
    const cdp=await page.context().newCDPSession(page);
    const touches=(type,dx)=>cdp.send("Input.dispatchTouchEvent",{type,touchPoints:dx==null?[]:[
        {x:125-dx,y:145,id:1},{x:125+dx,y:145,id:2}]});
    await touches("touchStart",24);
    for(const distance of [28,34,42,48]){await touches("touchMove",distance);await page.waitForTimeout(30);}
    await touches("touchEnd");
    await page.waitForFunction(z=>!testMap._animatingZoom && testMap.getZoom()>=z+.7,zoom);
    const afterPinch=await pixel(125,145);
    assert.ok(Math.abs(anchor[0]-afterPinch[0])<.00009 && Math.abs(anchor[1]-afterPinch[1])<.00009,`pinch anchor ${anchor} → ${afterPinch}`);
    await page.evaluate(()=>setLiveMapState(true,false,false));
    await settled(-165);
    await page.evaluate(()=>{setRideDirection(true,false,30);setHostActive(false);setRideDirection(true,true,20);});
    assert.equal(await angle(),-165);
    await page.evaluate(()=>{setHostActive(true);setRideDirection(false,true,165);});
    await settled(0);
    assert.equal(await page.locator(".course-camera").count(),0);
    await page.setViewportSize({width:872,height:342});
    await page.evaluate(()=>setRideDirection(true,true,43));await settled(-43);
    assert.ok(await page.evaluate(()=>testMap.getSize().x>=Math.hypot(innerWidth,innerHeight)));
    await page.evaluate(()=>setRideDirection(true,true,45));
    assert.equal(await angle(),-43,"small bearing fluctuations do not move the map");
    assert.deepEqual(errors,[]);await page.close();
    const history=await fixture(browser,"mode=full&source=street");
    assert.equal(await history.page.evaluate(()=>typeof window.setRideDirection),"undefined");
    assert.equal(await history.page.evaluate(()=>typeof window.setLiveMapState),"undefined");
    assert.equal(await history.page.locator("#mapNorth").isVisible(),false);
    await history.page.close();
}
(async()=>{
    const browser=await chromium.launch(process.env.MAP_BROWSER?{executablePath:process.env.MAP_BROWSER}:{channel:"chrome"});
    try {
        if(!process.env.MAP_TEST || process.env.MAP_TEST==="landmarks"){
            for(const test of [currentRoadMatch,liveRoadLabels,offlineLandmarks,landmarkClearOfCrosshair,areaLandmarkDensity,liveLandmarkHeading,onlineLandmarks,landmarksAvoidStreetNames,mixedLandmarks,morePlacesAtStreetLevel,respectFacilityAccess,localLabelAvoidance,navigationLabelsStayClear]){
                await test(browser);console.log("PASS",test.name);
            }
            if(process.env.MAP_TEST==="landmarks")return;
        }
        await trimMapPicks(browser);console.log("PASS",trimMapPicks.name);
        if(process.env.MAP_TEST==="trim"){
            for(const test of [trimAcrossRecordedPause,editorMapGestures]){await test(browser);console.log("PASS",test.name);}
            return;
        }
        await liveHighDensityOverlays(browser);console.log("PASS",liveHighDensityOverlays.name);
        await liveMapStartup(browser);console.log("PASS",liveMapStartup.name);
        await livePauseJoins(browser);console.log("PASS",livePauseJoins.name);
        await savedPauseJoins(browser);console.log("PASS",savedPauseJoins.name);
        await livePositionColors(browser);console.log("PASS",livePositionColors.name);
        await directLiveNavigation(browser);console.log("PASS",directLiveNavigation.name);
        if(process.env.MAP_TEST==="direct")return;
        await navigationRiderPosition(browser);console.log("PASS",navigationRiderPosition.name);
        await rideHeadingAndRotatedGestures(browser);console.log("PASS",rideHeadingAndRotatedGestures.name);
        if(process.env.MAP_TEST==="heading")return;
        await plannedCourseBeforeFirstFix(browser);console.log("PASS",plannedCourseBeforeFirstFix.name);
        await cancelOverviewBeforeFirstFix(browser);console.log("PASS",cancelOverviewBeforeFirstFix.name);
        await liveWarningClearsAttribution(browser);console.log("PASS",liveWarningClearsAttribution.name);
        await selectTerrainByVisibleFrame(browser);console.log("PASS",selectTerrainByVisibleFrame.name);
        for(const test of [offlinePriorityUsesActualTilesAcrossPackages,rasterWeakNetworkFallbackAndRecovery,partialVectorCoverageRecoversWithoutDiscardingPreferredStyle,vectorOfflinePanAndReconnectDrawsRoadsAtRest,emptyVector404CannotHideDownloadedRoads,partialRasterFailuresKeepHealthyTilesAndRetryOnlyHoles,adjacentPackExtentsShareOneVisibleTile,sharedAttributionOnceWhenOnlineFillsTheEdge,disconnectedWithoutUsableLocalTile,numberedClimbsStayOnRecordedGeometry,cachedTerrainLibraryWithoutSavedCourses,recordedOverviewExcludesDistantCourse,layerChoicesAcrossMapScreens,standaloneLayerChoicesStayOnMap,nativePickerOpensWithoutRegionData,preferredRegionOnlyWinsWhereItHasCoverage,trimAcrossRecordedPause,editorMapGestures,optionalTerrainOverlay,coursePackPreview,drawingWithoutGps,offlineTileThemes,sheetAndPacks,retryAndEmpty,liveAndCourse,localRetryAndFallback,dateLineRoutes]){await test(browser);console.log("PASS",test.name);}
    } finally {await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
