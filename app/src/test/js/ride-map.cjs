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
async function fixture(browser,query,{site=origin,packs=localPacks,track=[],routePoints=recorded,failRoute=false,noWebGL=false,terrainInfo={available:false,enabled:false},terrainCells=[[3414,1686,true],[3415,1686,false]],size={width:320,height:420},touch=false,onlineFailure=false,localFailure,vectorFixture=false,clock=false,offline=false}={}){
    const page = await browser.newPage({viewport:size,hasTouch:touch,isMobile:touch});
    const state = {persisted:[],shadeTiles:0,onlineTiles:0,failTiles:onlineFailure,failRoute,track,packs,localTiles:[],onlineFailures:0,onlineSuccesses:0,onlineUrls:[],blockedTiles:0};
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
                return route.fulfill({contentType:"application/x-protobuf",headers:{"Access-Control-Allow-Origin":"*"},body:mvt});
            }
            if(state.failTiles==="stall")return;
            const failure=typeof state.failTiles==="function"?state.failTiles(u):state.failTiles;
            return failure?route.abort("failed"):route.fulfill({contentType:"image/png",body:png});
        }
        if(file==="unavailable-tile"){state.blockedTiles++;return route.fulfill({status:503,headers:{"Cache-Control":"no-store"}});}
        if(file==="terrain.json")return route.fulfill({json:terrainInfo});
        if(file==="open-layers" || file==="update-layers")return route.abort("aborted");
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
        if(file==="packs.json")return route.fulfill({json:state.packs});
        if(file==="route.json")return state.failRoute?route.fulfill({status:503}):route.fulfill({json:routePoints});
        if(file==="replay.json")return route.fulfill({json:[]});
        if(file==="track.json")return route.fulfill({json:state.track.splice(0)});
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
        if(vectorFixture && file==="online-positron.json")return route.fulfill({json:{version:8,
            sources:{openmaptiles:{type:"vector",tiles:["https://tiles.openfreemap.org/test/{z}/{x}/{y}.pbf"],maxzoom:18}},
            layers:[{id:"paper",type:"background"},{id:"line",source:"openmaptiles","source-layer":"roads",type:"line",
                paint:{"line-color":"#ff1200","line-width":5}}]}});
        if(!/^[a-z.\-]+$/.test(file) || !fs.existsSync(path.join(assets,file)))return route.fulfill({status:404});
        if(noWebGL && (file==="maplibre-gl.js" || file==="leaflet-maplibre-gl.js"))return route.fulfill({contentType:types[".js"],body:""});
        let body=fs.readFileSync(path.join(assets,file),"utf8");
        // Observe the actual Leaflet camera/renderers without exposing test hooks in the app.
        if(file==="leaflet.js")body+="\n;L.Map.addInitHook(function(){window.testMap=this;});";
        return route.fulfill({contentType:types[path.extname(file)],body});
    });
    await page.goto(site+"/map/index.html?"+query);
    await page.waitForFunction(()=>typeof window.setMapBrowsing==="function" && document.querySelector("#source").textContent);
    return {page,state,errors};
}
const offlineFixture=(browser,query,options={})=>fixture(browser,query,{...options,offline:true});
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
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("没有可显示的离线地图"));
    assert.equal(await page.locator(".local-map-cell img").count(),0);
    await move(30.24,120.115,16);
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("部分区域缺少离线地图"));
    assert.equal(await page.locator("#source").innerText(),"底图");
    await page.getByRole("button",{name:"查看全程"}).click();
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="西湖与周边" && document.querySelector("#message").hidden);
    assert.deepEqual(state.persisted,[]);
    state.packs=[localPacks[0]];
    await page.getByRole("button",{name:"选择地图图层"}).click();
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("没有可显示的离线地图"));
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
async function liveAndCourse(browser){
    const {page,state,errors}=await offlineFixture(browser,"mode=live&source=offline");
    await page.evaluate(()=>{setMapBrowsing(false);setMapBrowsing(true);testMap.fire("dragstart");testMap.setView([37.4,116.6],12,{animate:false});});
    state.track.push([10000,1,1,30.24,120.14],[11000,2,1,30.245,120.145]);
    await page.waitForSelector(".rider-dot",{state:"attached"});
    assert.ok((await page.evaluate(()=>testMap.getCenter().lat))>37);
    await page.waitForFunction(()=>document.querySelector("#source").textContent.startsWith("滨海地区"));
    await page.evaluate(()=>setMapBrowsing(false));
    assert.equal(await page.locator("#follow").getAttribute("aria-pressed"),"true");
    assert.ok(Math.abs((await page.evaluate(()=>testMap.getCenter().lat))-30.245)<.001);
    await page.waitForFunction(()=>document.querySelector("#source").textContent.startsWith("西湖与周边"));
    await page.evaluate(()=>{setMapBrowsing(true);setCourseOverlay([[[30.22,120.12],[30.23,120.13]],[[30.26,120.16],[30.27,120.17]]]);});
    const paths=()=>page.evaluate(()=>{
        const rows=[];testMap.eachLayer(l=>{if(l instanceof L.Polyline && l.options.renderer && l.options.renderer.options.pane==="courseLines")rows.push([l.getLatLngs().length,l.options.dashArray || null]);});
        return rows;
    });
    assert.deepEqual(await paths(),[[2,null],[2,"8 6"]]);
    await page.getByRole("button",{name:"查看全程"}).click();
    assert.equal(await page.evaluate(()=>testMap.getBounds().contains([30.22,120.12]) && testMap.getBounds().contains([30.27,120.17]) && testMap.getBounds().contains([30.245,120.145])),true);
    await page.waitForSelector(".leaflet-tile-loaded",{state:"attached"});
    await snapshot(page,"offline-course-light");
    await page.evaluate(()=>setCourseOverlay([]));assert.deepEqual(await paths(),[]);
    await page.evaluate(()=>setCourseOverlay([[[30.24,120.14],[30.25,120.15]]]));
    assert.deepEqual(await paths(),[[1,null],[1,"8 6"]]);
    await page.evaluate(()=>{setMapBrowsing(true);testMap.fire("dragstart");testMap.setView([37.4,116.6],12,{animate:false});setHostActive(false);setMapBrowsing(false);setHostActive(true);});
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
            await page.getByRole("button",{name:"查看所选赛段"}).click();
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
    for(const mode of ["full","live","replay","draw","trim","terrain"]){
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
async function recordedOverviewExcludesDistantCourse(browser){
    const {page,state,errors}=await offlineFixture(browser,"mode=live&source=offline");
    await page.evaluate(()=>{setMapBrowsing(true);setCourseOverlay([[[37.4,116.5],[37.45,116.55]]]);showRecordedOverview();});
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
        {packs:[wideLake],localFailure:()=>true,offline:true});
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("当前无网络"));
    assert.match(await page.locator("#status").textContent(),/没有可显示的离线地图/);
    assert.doesNotMatch(await page.locator("#source").textContent(),/西湖/);assert.equal(state.onlineTiles,0);
    const [request]=await Promise.all([page.waitForRequest(q=>q.url().includes("/open-layers")),page.locator("#layers").click()]);
    const u=new URL(request.url());assert.equal(u.searchParams.get("covered"),"");assert.equal(u.searchParams.get("actual"),"");
    assert.deepEqual(errors,[]);await page.close();
}
async function rideHeadingAndRotatedGestures(browser){
    const ride=await fixture(browser,"mode=live&source=vector&priority=online",{
        vectorFixture:true,touch:true,track:[[Date.now(),1,1,30.245,120.145]]});
    const {page,errors}=ride;
    const angle=()=>page.evaluate(()=>parseFloat(document.body.style.getPropertyValue("--map-turn")));
    const settled=a=>page.waitForFunction(value=>parseFloat(document.body.style.getPropertyValue("--map-turn"))===value,a);
    await page.waitForSelector(".rider-dot");
    await page.evaluate(()=>{setMapBrowsing(true);setRideDirection(true,true,90);});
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
    assert.ok(handle.x>=0 && handle.x+handle.width<=320 && handle.y<50);
    await page.getByRole("button",{name:"选择地图图层"}).click();
    await page.getByRole("button",{name:/基础地图 街道与建筑/}).click();
    await page.getByRole("button",{name:"完成",exact:true}).click();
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
    await page.evaluate(()=>setMapBrowsing(false));
    await settled(-165);
    await page.evaluate(()=>{setRideDirection(true,false,30);setHostActive(false);setRideDirection(true,true,20);});
    assert.equal(await angle(),-165);
    await page.evaluate(()=>{setHostActive(true);setRideDirection(false,true,165);});
    await settled(0);
    assert.equal(await page.locator(".course-camera").count(),0);
    await page.setViewportSize({width:520,height:290});
    await page.evaluate(()=>setRideDirection(true,true,43));await settled(-43);
    assert.ok(await page.evaluate(()=>testMap.getSize().x>=Math.hypot(innerWidth,innerHeight)));
    await page.evaluate(()=>setRideDirection(true,true,45));
    assert.equal(await angle(),-43,"small bearing fluctuations do not move the map");
    assert.deepEqual(errors,[]);await page.close();
    const history=await fixture(browser,"mode=full&source=street");
    assert.equal(await history.page.evaluate(()=>typeof window.setRideDirection),"undefined");
    assert.equal(await history.page.locator("#mapNorth").isVisible(),false);
    await history.page.close();
}
(async()=>{
    const browser=await chromium.launch(process.env.MAP_BROWSER?{executablePath:process.env.MAP_BROWSER}:{channel:"chrome"});
    try {
        await rideHeadingAndRotatedGestures(browser);console.log("PASS",rideHeadingAndRotatedGestures.name);
        if(process.env.MAP_TEST==="heading")return;
        await selectTerrainByVisibleFrame(browser);console.log("PASS",selectTerrainByVisibleFrame.name);
        for(const test of [offlinePriorityUsesActualTilesAcrossPackages,rasterWeakNetworkFallbackAndRecovery,partialVectorCoverageRecoversWithoutDiscardingPreferredStyle,vectorOfflinePanAndReconnectDrawsRoadsAtRest,emptyVector404CannotHideDownloadedRoads,partialRasterFailuresKeepHealthyTilesAndRetryOnlyHoles,adjacentPackExtentsShareOneVisibleTile,sharedAttributionOnceWhenOnlineFillsTheEdge,disconnectedWithoutUsableLocalTile,numberedClimbsStayOnRecordedGeometry,cachedTerrainLibraryWithoutSavedCourses,recordedOverviewExcludesDistantCourse,layerChoicesAcrossMapScreens,standaloneLayerChoicesStayOnMap,nativePickerOpensWithoutRegionData,preferredRegionOnlyWinsWhereItHasCoverage,trimAcrossRecordedPause,editorMapGestures,optionalTerrainOverlay,coursePackPreview,drawingWithoutGps,offlineTileThemes,sheetAndPacks,retryAndEmpty,liveAndCourse,localRetryAndFallback,dateLineRoutes]){await test(browser);console.log("PASS",test.name);}
    } finally {await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
