/* Local ride samples only. Missing seconds and recording breaks are never interpolated. */
window.RoadReplay = function (map, rows, positionChanged, staticMap) {
    "use strict";
    // The final observation for a second defines the chart, cursor and route color together.
    rows=rows.filter(function(row,index){return index===rows.length-1 || rows[index+1][0]!==row[0];});
    var palette=["#18bf55","#48c94c","#85d043","#c1d737","#e4d423","#f6c315","#ffa318","#ff801e","#f45f20","#e74325"];
    var routeColor=document.body.classList.contains("dark")?"#63dbc8":"#087f8c";
    var metrics={speed:[5,"速度","km/h",1],power:[6,"功率","W",0],heart:[7,"心率","bpm",0],altitude:[8,"海拔","m",0]};
    var colors=L.layerGroup().addTo(map), progress=L.layerGroup().addTo(map), marker=null;
    var lastMetric=null, lastSecond=null, range=null, runs=[], previous=null, longitude=null, validCount=0;
    var id=function(key){return document.getElementById(key);};
    function coordinate(r) {return typeof r[3]==="number" && typeof r[4]==="number" && Math.abs(r[3])<=90 && Math.abs(r[4])<=180;}
    rows.forEach(function(r) {
        if(!coordinate(r)) { if(r[3]!==null || r[4]!==null)previous=null; return; }
        var lon=r[4]+(longitude===null?0:360*Math.round((longitude-r[4])/360));
        if(!previous || r[2]!==previous[2] || r[1]-previous[1]>5000 || r[1]<previous[1])runs.push([]);
        runs[runs.length-1].push({row:r,point:[r[3],lon]});
        longitude=lon;previous=r;validCount++;
    });
    // Limit redraw work on long rides while preserving every gap and each segment's endpoints.
    var stride=Math.max(1,Math.ceil(validCount/6000));
    runs=runs.map(function(run){return run.filter(function(p,i){
        if(i===0 || i===run.length-1 || i%stride===0)return true;
        return [5,6,7,8].some(function(column){
            var missing=p.row[column]===null;
            return missing!==(run[i-1].row[column]===null) || missing!==(run[i+1].row[column]===null);
        });
    });});
    function value(r) {var n=range?r[range.column]:null;return typeof n==="number" && isFinite(n)?n:null;}
    function bin(r) {var n=value(r);return n===null?-1:Math.min(9,Math.floor(10*(n-range.low)/Math.max(.0001,range.high-range.low)));}
    var progressGroups={}, progressRuns=[], paintedMetric=null, paintedSecond=-Infinity;
    function edgeColor(a,b) {
        var bucket=range?bin(b.row):-2;
        if(range && value(a.row)===null)bucket=-1;
        return bucket===-2?routeColor:bucket<0?"#91a2a7":palette[bucket];
    }
    function stroke(chains,color,opacity) {
        return L.polyline(chains,{color:color,weight:4.2,opacity:opacity,lineCap:"butt",lineJoin:"round",interactive:false,smoothFactor:0});
    }
    // Forward playback only appends newly reached edges and updates the affected color
    // layers. A backward seek or metric change rebuilds once; the basemap stays intact.
    function paintProgress(until) {
        if(paintedMetric!==lastMetric || until<paintedSecond) {
            progress.clearLayers();progressGroups={};
            progressRuns=runs.map(function(){return {index:1,color:null,chain:null};});
            paintedMetric=lastMetric;
        }
        paintedSecond=until;
        var changed={};
        runs.forEach(function(run,index){
            var cursor=progressRuns[index];
            while(cursor.index<run.length && run[cursor.index].row[0]<=until) {
                var a=run[cursor.index-1],b=run[cursor.index],color=edgeColor(a,b);
                var group=progressGroups[color] || (progressGroups[color]={chains:[],layer:null});
                if(cursor.color===color)cursor.chain.push(b.point);
                else {cursor.chain=[a.point,b.point];group.chains.push(cursor.chain);cursor.color=color;}
                changed[color]=true;cursor.index++;
            }
        });
        Object.keys(changed).forEach(function(color){
            var group=progressGroups[color];
            if(group.layer)group.layer.setLatLngs(group.chains);
            else group.layer=stroke(group.chains,color,1).addTo(progress);
        });
    }
    function paint(until,target,opacity) {
        if(target===progress){paintProgress(until);return;}
        var groups={};
        runs.forEach(function(run) {
            var priorColor=null, chain=null;
            for(var i=1;i<run.length;i++) {
                if(run[i].row[0]>until)break;
                var a=run[i-1],b=run[i],color="#9aafb8";
                if(color===priorColor)chain.push(b.point);
                else {chain=[a.point,b.point];(groups[color]||(groups[color]=[])).push(chain);priorColor=color;}
            }
        });
        target.clearLayers();
        Object.keys(groups).forEach(function(color){
            stroke(groups[color],color,opacity).addTo(target);
        });
    }
    function setMetric(metric) {
        if(metric===lastMetric)return;
        lastMetric=metric;range=null;
        var spec=metrics[metric],low=Infinity,high=-Infinity;
        if(spec)rows.forEach(function(r){var n=r[spec[0]];if(typeof n==="number" && isFinite(n)){low=Math.min(low,n);high=Math.max(high,n);}});
        if(spec && low!==Infinity)range={column:spec[0],low:low,high:high};
        id("legend").hidden=!range;
        if(range) {
            id("legendTitle").textContent=spec[1]+" · "+spec[2];
            id("legendLow").textContent=low.toFixed(spec[3]);
            id("legendHigh").textContent=high.toFixed(spec[3]);
        }
        paint(Infinity,colors,.24);
    }
    var fixes=rows.filter(coordinate), lastPaused=null;
    return function(second,metric,paused) {
        if(second===lastSecond && metric===lastMetric && paused===lastPaused)return;
        lastSecond=second;lastPaused=paused;
        setMetric(metric);paint(second,progress,1);
        if(staticMap)return;
        var lo=0,hi=fixes.length;
        while(lo<hi){var mid=Math.floor((lo+hi)/2);if(fixes[mid][0]<=second)lo=mid+1;else hi=mid;}
        var row=fixes[lo-1];
        if(!row) {
            if(marker){map.removeLayer(marker);marker=null;}
            positionChanged(null);return;
        }
        var point=[row[3],row[4]+360*Math.round((map.getCenter().lng-row[4])/360)];
        if(!marker)marker=L.marker(point,{interactive:false,zIndexOffset:1000,
            icon:L.divIcon({className:"rider-dot",html:"<span></span>",iconSize:[34,34],iconAnchor:[17,17]})}).addTo(map);
        else marker.setLatLng(point);
        var element=marker.getElement();
        if(element) {
            element.classList.toggle("stale",row[0]!==second || !!paused);
            element.classList.toggle("paused",!!paused);
        }
        positionChanged(point);
    };
};
