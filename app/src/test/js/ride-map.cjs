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
async function fixture(browser,query,{packs=localPacks,track=[],routePoints=recorded,failRoute=false,noWebGL=false,size={width:320,height:420}}={}){
    const page = await browser.newPage({viewport:size});
    const state = {persisted:[],onlineTiles:0,failTiles:false,failRoute,track,packs};
    const errors = [];
    page.on("pageerror",e=>errors.push(e.message));
    await page.route("**/*",async route=>{
        const u=new URL(route.request().url()), file=u.pathname.replace(/^\/map\//,"");
        if(u.origin!==origin){
            state.onlineTiles++;
            return state.failTiles?route.abort("failed"):route.fulfill({contentType:"image/png",body:png});
        }
        if(file==="select-source"){
            state.persisted.push(u.searchParams.get("source"));
            return route.fulfill({status:204});
        }
        if(file==="packs.json")return route.fulfill({json:state.packs});
        if(file==="route.json")return state.failRoute?route.fulfill({status:503}):route.fulfill({json:routePoints});
        if(file==="track.json")return route.fulfill({json:state.track.splice(0)});
        if(file.startsWith("tiles/")){
            if(localTiles && file.startsWith("tiles/lake/")){
                const [z,x,y]=file.slice("tiles/lake/".length).split("/").map(Number);
                const hit=localTiles.get(z,x,2**z-1-y);
                if(hit)return route.fulfill({contentType:"image/webp",body:Buffer.from(hit.tile_data)});
            }
            return route.fulfill({contentType:"image/png",body:png});
        }
        if(!/^[a-z.\-]+$/.test(file) || !fs.existsSync(path.join(assets,file)))return route.fulfill({status:404});
        if(noWebGL && (file==="maplibre-gl.js" || file==="leaflet-maplibre-gl.js"))return route.fulfill({contentType:types[".js"],body:""});
        let body=fs.readFileSync(path.join(assets,file),"utf8");
        // Observe the actual Leaflet camera/renderers without exposing test hooks in the app.
        if(file==="leaflet.js")body+="\n;L.Map.addInitHook(function(){window.testMap=this;});";
        return route.fulfill({contentType:types[path.extname(file)],body});
    });
    await page.goto(origin+"/map/index.html?"+query);
    await page.waitForFunction(()=>typeof window.setMapBrowsing==="function" && document.querySelector("#source").textContent);
    return {page,state,errors};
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
        assert.equal(state.onlineTiles,0);
        await page.close();
    }
}
async function sheetAndPacks(browser){
    const {page,state,errors}=await fixture(browser,"mode=full&source=offline&theme=dark");
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="西湖与周边");
    await page.waitForSelector(".leaflet-tile-loaded",{state:"attached"});
    await snapshot(page,"offline-route-dark");
    assert.equal(state.onlineTiles,0);
    await page.getByRole("button",{name:"选择地图图层"}).click();
    assert.deepEqual(await page.locator("#layerList h2").allTextContents(),["在线地图","离线地图"]);
    assert.equal(await page.locator(".online-group .swatch").evaluateAll(rows=>new Set(rows.map(r=>getComputedStyle(r).backgroundImage)).size),3);
    assert.equal(await page.locator(".layer-row[aria-pressed=true]").count(),1);
    await snapshot(page,"layer-menu-dark-320");
    await page.keyboard.press("Shift+Tab");
    assert.match(await page.evaluate(()=>document.activeElement.textContent),/跨日界线地区/);
    await page.keyboard.press("Escape");
    assert.equal(await page.evaluate(()=>document.activeElement.id),"layers");
    await page.getByRole("button",{name:"选择地图图层"}).click();
    await page.getByRole("button",{name:"跨日界线地区"}).click();
    await page.waitForFunction(()=>document.querySelector("#retry").textContent==="查看范围");
    await page.getByRole("button",{name:"查看范围"}).click();
    await page.waitForFunction(()=>document.querySelector("#message").hidden);
    const center=await page.evaluate(()=>testMap.getCenter().lng);
    assert.ok(Math.abs(Math.abs(center)-180)<1,center);
    assert.equal(await page.locator(".leaflet-tile-pane").evaluate(el=>getComputedStyle(el).filter),"none");
    assert.equal(await page.locator(".leaflet-tile-pane .leaflet-layer").first().evaluate(el=>getComputedStyle(el).filter),"none");
    await page.locator(".credit").first().click();
    assert.match(await page.locator("#creditText").innerText(),/日期变更线测试/);
    await page.getByRole("button",{name:"关闭",exact:true}).click();
    await page.getByRole("button",{name:"查看全程"}).click();
    assert.equal(await page.locator("#roads").inputValue(),"pack-date");
    await page.evaluate(()=>setPreferredMapSource("offline"));
    await page.waitForFunction(()=>document.querySelector("#source").textContent==="西湖与周边");
    assert.deepEqual(state.persisted,["pack-date"]);
    assert.equal(state.onlineTiles,0);
    state.packs=[localPacks[0]];
    await page.getByRole("button",{name:"选择地图图层"}).click();
    await page.waitForFunction(()=>!Array.from(document.querySelector("#roads").options).some(o=>o.value==="pack-lake"));
    assert.equal(await page.locator(".offline-group").getByRole("button").count(),2);
    assert.equal(await page.locator("#roads").inputValue(),"offline");
    assert.deepEqual(errors,[]);await page.close();
}
async function retryAndEmpty(browser){
    const {page,state,errors}=await fixture(browser,"mode=full&source=offline",{packs:[]});
    await page.getByRole("button",{name:"选择图层",exact:true}).click();
    assert.match(await page.locator(".offline-group").textContent(),/暂无离线地区/);
    state.failTiles=true;
    await page.getByRole("button",{name:/基础地图 街道与建筑/}).click();
    await page.waitForFunction(()=>document.querySelector("#status").textContent.includes("未能载入"));
    state.failTiles=false;
    await page.getByRole("button",{name:"重试"}).click();
    await page.waitForFunction(()=>document.querySelector(".street-tiles .leaflet-tile-loaded") && document.querySelector("#message").hidden);
    await page.setViewportSize({width:280,height:230});
    await page.getByRole("button",{name:"选择地图图层"}).click();
    assert.equal(await page.locator("#layerList").evaluate(e=>e.scrollHeight>e.clientHeight),true);
    await page.getByRole("button",{name:/骑行地图 骑行线路与地形/}).click();
    await page.waitForSelector(".cycle-tiles .leaflet-tile-loaded",{state:"attached"});
    assert.deepEqual(state.persisted,["street","cycle"]);
    assert.deepEqual(errors,[]);await page.close();
}
async function liveAndCourse(browser){
    const {page,state,errors}=await fixture(browser,"mode=live&source=offline");
    await page.evaluate(()=>{setMapBrowsing(false);setMapBrowsing(true);testMap.fire("dragstart");testMap.setView([37.4,116.6],12,{animate:false});});
    state.track.push([10000,1,1,30.24,120.14],[11000,2,1,30.245,120.145]);
    await page.waitForSelector(".rider-dot",{state:"attached"});
    assert.ok((await page.evaluate(()=>testMap.getCenter().lat))>37);
    await page.evaluate(()=>setMapBrowsing(false));
    assert.equal(await page.locator("#follow").getAttribute("aria-pressed"),"true");
    assert.ok(Math.abs((await page.evaluate(()=>testMap.getCenter().lat))-30.245)<.001);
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
    await page.waitForFunction(()=>document.querySelector("#status").textContent==="此设备无法显示标准地图");
    await page.getByRole("button",{name:"选择图层",exact:true}).click();
    await page.getByRole("button",{name:/基础地图 街道与建筑/}).click();
    await page.waitForSelector(".street-tiles .leaflet-tile-loaded",{state:"attached"});
    assert.deepEqual(errors,[]);await page.close();
}
async function dateLineRoutes(browser){
    const segments=[[[.1,-179.7],[.11,179.94]],[[.13,-180.14],[.15,-180.2]],[[.18,179.72]]];
    const {page,state,errors}=await fixture(browser,"mode=full&source=offline",{routePoints:segments});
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
    assert.equal(await page.locator("#source").innerText(),"跨日界线地区");
    assert.equal(state.onlineTiles,0);assert.deepEqual(errors,[]);await page.close();
    const one=await fixture(browser,"mode=full&source=offline",{routePoints:[[[.1,180.2]]]});
    assert.equal(await one.page.locator(".route-pin").count(),1);
    assert.ok(Math.abs((await one.page.evaluate(()=>testMap.getCenter().lng))-180.2)<.01);
    await one.page.close();
}
(async()=>{
    const browser=await chromium.launch(process.env.MAP_BROWSER?{executablePath:process.env.MAP_BROWSER}:{channel:"chrome"});
    try {
        for(const test of [offlineTileThemes,sheetAndPacks,retryAndEmpty,liveAndCourse,localRetryAndFallback,dateLineRoutes]){await test(browser);console.log("PASS",test.name);}
    } finally {await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
