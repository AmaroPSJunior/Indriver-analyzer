const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const root = path.join(__dirname, '..');
const source = fs.readFileSync(path.join(root, 'app/src/main/java/com/uberanalyzer/MainActivity.kt'), 'utf8');

function webViewHistoryMatchesRegionCallback() {
    const load = source.match(/webView\.loadDataWithBaseURL\(\s*([^,\n]+),\s*mapHtml,\s*"text\/html",\s*"UTF-8",\s*([^)\n]+)\)/);
    const gate = source.match(/webView\.url\s*!=\s*("[^"]+"|[A-Z_][A-Z_0-9]*)/);
    const navigation = source.match(/request\.url\.toString\(\)\s*!=\s*("[^"]+"|[A-Z_][A-Z_0-9]*)/);
    assert(load && gate && navigation, 'expected the map load, callback and navigation guards');
    const resolve = raw => {
        const expression = raw.trim();
        if (expression.startsWith('"')) return JSON.parse(expression);
        if (expression === 'null') return null;
        const constant = source.match(new RegExp('const val ' + expression + '\\s*=\\s*("[^"]+")'));
        return constant ? JSON.parse(constant[1]) : undefined;
    };
    const origin = resolve(load[1]);
    assert.equal(origin,'https://indrive-analyzer.invalid/');
    // WebView exposes the history URL, or about:blank when omitted (Chromium testHistoryUrl).
    const visibleUrl = resolve(load[2]) ?? 'about:blank';
    assert.equal(visibleUrl, resolve(gate[1]), 'trusted map must be able to deliver verified Region verdicts');
    assert.equal(origin, resolve(navigation[1]), 'navigation remains limited to the trusted map URL');
}
webViewHistoryMatchesRegionCallback();

const providers = fs.readFileSync(path.join(root, 'app/src/main/assets/map-providers.js'), 'utf8');
const html = source.split('val mapHtml = """')[1].split('""".trimIndent()')[0];
const geometry = fs.readFileSync(path.join(root, 'app/src/main/assets/region-geometry.js'), 'utf8');
const js = html.match(/<script>([\s\S]*?)<\/script>/)[1].replace('${mapProvidersJs}', providers).replace('${regionGeometryJs}', geometry);
const compiled = new vm.Script(js); // Catch syntax errors in the actual Kotlin raw-string payload.
let ready = 0;
const layers = new Set();
const activeOverlays = new Set();
const status = {style: {}, textContent: ''};
const mapEvents = {};
const inputEvents = {};
const mapContainer = {style: {}, addEventListener(type, handler) { inputEvents[type] = handler; }};
const pins = [];
const proofResults = [];
const regionPreviews = [];
const regionBounds = {type:'region'};
const fits = [];
const windowEvents = {};
let invalidations = 0;
const addressRequests = new Map();
const map = {setView() { return this; }, removeLayer(layer) { layers.delete(layer); activeOverlays.delete(layer); }, invalidateSize() { invalidations++; }, flyTo() {},
    distance() { return 0; }, fitBounds(bounds, options) { fits.push({bounds,options}); }, getContainer() { return mapContainer; }, on(type, handler) { mapEvents[type] = handler; }};
const created = [];
const overlays = [];
const selections = [];
let failRoute = false;
let delayRoute;
function overlay(kind, options) {
    const layer = {kind, options, events: {}, addTo() { overlays.push(this); activeOverlays.add(this); return this; },
        getLatLng() { return {lat:this.coords[0],lng:this.coords[1]}; }, setLatLng(coords) { this.coords = coords; return this; }, bindPopup() { return this; }, bindTooltip(text) { this.tooltip = text; return this; },
        on(event, fn) { this.events[event] = fn; return this; }, setLatLngs(latlngs) { this.latlngs = latlngs; return this; }, setStyle(style) { Object.assign(this.options, style); return this; }, setIcon(icon) { this.options.icon=icon; return this; }, bringToFront() {}};
    return layer;
}
const wheelTimers = [];
const context = {
    console, setTimeout(fn, ms) { if (ms === 120) wheelTimers.push(fn); return 0; }, clearTimeout() {}, Promise,
    document: {head: {appendChild() {}}, createElement() { return {}; }, getElementById() { return status; }},
    AndroidBridge: {onMapReady() { ready++; }, openRide(payload) { selections.push(JSON.parse(payload)); },
        onRegionGeometryVerdicts(token, ids) { proofResults.push([token, JSON.parse(ids)]); },
        onRegionPreview(...args) { regionPreviews.push(args); },
        proposeDirectionPin(lat, lng) { pins.push([lat, lng]); }},
    fetch(url) {
        if (url.includes('nominatim')) return new Promise(resolve => addressRequests.set(new URL(url).searchParams.get('q'), resolve));
        if (delayRoute) return new Promise(resolve => delayRoute.push(resolve));
        return failRoute ? Promise.reject(new Error('offline')) :
            Promise.resolve({json() { return Promise.resolve({routes: [{geometry: {coordinates: [[-46,-23],[-47,-24]]}}]}); }});
    },
    L: {
        map() { return map; }, divIcon(options) { return options; },
        circle(coords, options) { return Object.assign(overlay('circle', options).setLatLng(coords), {getBounds:()=>regionBounds, bringToBack(){}, setRadius(radius){this.radius=radius;}}); },
        marker(coords, options) { return overlay('marker', options).setLatLng(coords); },
        polyline(coords, options) { return overlay('line', options); },
        featureGroup: function(layers) { this.getBounds = () => ({ isValid: () => layers.length > 0, layers }); },
        tileLayer(url, options) {
            const layer = {url, options, events: {}, on(event, fn) { this.events[event] = fn; return this; }, addTo() { layers.add(this); return this; }};
            created.push(layer); return layer;
        }
    },
};
context.window = context;
context.addEventListener = (type, handler) => { windowEvents[type] = handler; };
vm.createContext(context);
compiled.runInContext(context);
assert.equal(ready, 0, 'document load is not map readiness');
context.initializeMap();
assert.equal(ready, 1);
const click = latlng => mapEvents.click({latlng});
click({lat: -23.53, lng: -46.53});
assert.equal(pins.length, 0, 'ordinary map taps cannot choose a direction pin');
context.setDirectionPin(true, null);
assert.equal(mapContainer.style.cursor, 'crosshair');
click({lat: NaN, lng: -46.53});
assert.equal(pins.length, 0);
click({lat: -23.53, lng: -46.53});
click({lat: -23.54, lng: -46.55});
assert.deepEqual(pins, [[-23.53, -46.53]], 'each selection sends only one request to the native confirmation');
context.setDirectionPin(false, [-23.53, -46.53]);
assert.equal(mapContainer.style.cursor, '');
assert.equal(overlays.length, 1, 'a confirmed target draws a separate marker');
context.setDirectionPin(false, null);
overlays.length = 0; // Only record subsequent ride overlays for the existing suite.
context.setMapProvider('carto', '', true);
assert.match(created.at(-1).url, /\.com\/dark_all\//);
const route = {}; layers.add(route);
context.setMapProvider('osm', '', false);
assert.equal(created.at(-1).url, 'https://tile.openstreetmap.org/{z}/{x}/{y}.png');
assert.equal(created.at(-1).options.className, '');
assert(layers.has(route), 'changing provider preserves route overlays');
context.setMapProvider('osm', '', true);
assert.equal(created.at(-1).options.className, 'osm-dark-tiles');
context.setMapProvider('carto', '', false);
assert.match(created.at(-1).url, /rastertiles\/voyager/);
const failed = created.at(-1);
failed.events.tileerror(); failed.events.tileerror(); failed.events.tileerror();
assert.match(created.at(-1).url, /tile.openstreetmap.org/);
context.updateMultiRouteMap(JSON.stringify([{passenger:"D'Ávila", passengerPhoto:'data:image/png;base64,abc', price:10, pickup:'', dropoff:''}]));
context.focusRouteByIdx(0); // Address validation must be visible outside the route-render loop.
assert.equal(typeof context.setMapProvider, 'function');
async function selectionTests() {
    const first = {passenger:"D'Ávila", passengerPhoto:'data:image/png;base64,abc', showName:false, showPhoto:true,
        price:25.5, pickup:"Rua D'Ávila, 120", dropoff:'Avenida Brasil, 42', pLat:-23, pLng:-46, dLat:-24, dLng:-47};
    const second = {...first, pickup:'Rua Segunda, 15', price:32};
    const flush = () => new Promise(resolve => setImmediate(resolve));
    context.updateMultiRouteMap(JSON.stringify([first, second]));
    await flush();
    const initial = overlays.slice();
    assert.equal(initial.length, 6, 'two markers and a line for each ride');
    const firstMarker = initial[0];
    assert.match(firstMarker.options.icon.html, /25,50/);
    assert.doesNotMatch(firstMarker.options.icon.html, /<img|D'Ávila|base64/);
    for (const layer of initial) layer.events.click();
    assert.equal(selections.length, 6);
    assert.equal(selections.filter(s => s.pickup === first.pickup && s.price === first.price).length, 3);
    assert.equal(selections.filter(s => s.pickup === second.pickup && s.price === second.price).length, 3);
    failRoute = true;
    overlays.length = 0;
    context.updateMultiRouteMap(JSON.stringify([second, first]));
    await flush();
    assert.equal(overlays.length,0,'real reorder does not detach and re-add unchanged routes');
    firstMarker.events.click();
    assert.equal(selections.length,7,'retained marker selects its original identity in new rank');
    assert.deepEqual(selections.at(-1), {pickup:first.pickup,dropoff:first.dropoff,price:first.price});
    assert.match(firstMarker.options.icon.html,/#22C55E/);
    initial[3].events.click();
    assert.deepEqual(selections.at(-1), {pickup:second.pickup,dropoff:second.dropoff,price:second.price});
    assert.match(initial[3].options.icon.html,/#00E5FF/);
    // Initial pinos must not wait for street-routing responses. Empty slots keep index/color.
    failRoute = false;
    delayRoute = [];
    context.updateMultiRouteMap('[]');
    overlays.length = 0;
    context.updateMultiRouteMap(JSON.stringify([{price:11}, second]));
    const immediate = overlays.filter(layer => layer.kind === 'marker');
    assert.equal(immediate.length, 2, 'show geocoded pins before street geometry');
    assert.match(immediate[0].options.icon.html, /#22C55E/);
    immediate[0].events.click();
    assert.equal(selections.at(-1).price, second.price);
    const delayed = delayRoute;
    delayRoute = undefined;
    context.updateMultiRouteMap('[]');
    delayed.forEach(resolve => resolve({json() { return Promise.resolve({routes: [{geometry: {coordinates:[[0,0]]}}]}); }}));
    await flush();
    immediate[0].events.click();
    assert.equal(selections.at(-1).price, second.price);
    // A resolved city/neighborhood center appears, but does not start navigation or route fetching.
    delayRoute = [];
    overlays.length = 0;
    context.updateMultiRouteMap(JSON.stringify([{...first, pickup:'Vila das Estrelas', pApprox:true}]));
    const estimated = overlays.filter(layer => layer.kind === 'marker');
    assert.equal(estimated.length, 2);
    assert.match(estimated[0].options.icon.html, /aproximad/i);
    assert.equal(delayRoute.length, 0);
    const sent = selections.length;
    estimated[0].events.click();
    estimated[1].events.click();
    assert.equal(selections.length, sent+2, 'approximate map geometry still sends the ORIGINAL text identity to native verification');
    assert.deepEqual(selections.at(-1), {pickup:'Vila das Estrelas',dropoff:first.dropoff,price:first.price});
    overlays.length = 0;
    context.updateMultiRouteMap(JSON.stringify([{...first, pickup:'Rua Nuvem', pApprox:true, pScope:'rua'}]));
    const street = overlays.find(layer => layer.kind === 'marker');
    assert.match(street.tooltip, /rua.*aproximad/i);
    assert.doesNotMatch(street.tooltip, /bairro|Nuvem,? (10|50)/i);
    assert.equal(delayRoute.length, 0);
    // Even if geocoding failed for the other endpoint, a visible marker
    // supplies the complete original text identity, never map coordinates.
    overlays.length = 0;
    context.updateMultiRouteMap(JSON.stringify([{...first,dLat:0,dLng:0}]));
    const single = overlays.filter(l => l.kind === 'marker');
    assert.equal(single.length,1);
    single[0].events.click();
    assert.deepEqual(selections.at(-1),{pickup:first.pickup,dropoff:first.dropoff,price:first.price});
    // Different colors/positions all emit their own immutable identity.
    delayRoute=undefined; overlays.length=0;
    const colors = Array.from({length:5},(_,i)=>({...first,pickup:'Rua Origem '+(i+10),dropoff:'Rua Destino '+(i+20),price:40+i}));
    context.updateMultiRouteMap(JSON.stringify(colors));
    await flush();
    assert.equal(overlays.length,15);
    for (let i=0;i<colors.length;i++) {
        const row=colors[i];
        for (const layer of overlays.slice(i*3,i*3+3)) {
            layer.events.click();
            assert.deepEqual(selections.at(-1),{pickup:row.pickup,dropoff:row.dropoff,price:row.price});
        }
    }
    const count=selections.length;
    context.setDirectionPin(true,null);
    overlays[2].events.click();
    assert.equal(selections.length,count,'direction-pin picking never opens an original ride');
    context.setDirectionPin(false,null);
    const obsolete=overlays[6];
    context.updateMultiRouteMap(JSON.stringify([colors[4],colors[0]]));
    obsolete.events.click();
    assert.equal(selections.length,count,'removed color cannot open a vanished ride');
    console.log('Map tests passed: readiness, providers, themes, fare labels, marker/route selection, reordered queue, stale events and offline routes.');
}
async function viewportTests() {
    const driver = [-23.51, -46.71], manual = [-23.51, -46.44], address = [-23.52, -46.42];
    const flush = () => new Promise(resolve => setImmediate(resolve));
    const has = coords => fits.at(-1).bounds.layers.some(l => JSON.stringify(l.coords) === JSON.stringify(coords));
    const results = coords => ({json: async () => [{lat: coords[0], lon: coords[1]}]});
    context.setDirectionPin(false, manual);
    context.updateDriverLocation(...driver);
    assert(has(driver) && has(manual), 'first GPS fix includes the manual point and driver');
    const ride = {pickup:'Rua das Flores, 90', dropoff:'Rua das Pedras, 55', price:15, pLat:-23.61,pLng:-46.66,dLat:-23.67,dLng:-46.54};
    context.updateMultiRouteMap(JSON.stringify([ride]));
    assert(has(driver) && has(manual) && has([ride.pLat, ride.pLng]), 'routes do not displace the manual target');
    context.setDirectionPin(false, null);
    context.updateInterestPoints(JSON.stringify([{address:'Alvo atual',visible:true}]), 'Alvo atual');
    await flush();
    assert.equal(addressRequests.size, 0, 'do not geocode the active target again, even if it is a saved POI');
    context.setDirectionPin(false, address);
    assert(has(driver) && has(address) && has([ride.dLat, ride.dLng]), 'frame the exact target coordinate supplied by Android');
    const last = fits.at(-1);
    inputEvents.wheel();
    context.setDirectionPin(false, address);
    assert.equal(fits.at(-1), last, 'repeat of the same target respects manual zoom');
    mapEvents.dragstart();
    context.updateMultiRouteMap('[]');
    assert.equal(fits.at(-1), last, 'updates respect a manual pan');
    context.setDirectionPin(false, manual);
    assert(has(driver) && has(manual), 'changing target re-enables framing with no ride');
}
async function regionTests() {
    mapEvents.dragend();
    wheelTimers.splice(0).forEach(fn => fn());
    const center = [-23.51, -46.71];
    const ride = {pickup:'Rua das Flores, 90', dropoff:'Rua das Pedras, 55', price:21,pLat:-23.61,pLng:-46.66,dLat:-23.67,dLng:-46.54};
    const render = rows => context.updateMultiRouteMap(JSON.stringify(rows));
    context.setRegionFilter(true, center, 1200, false);
    assert.equal(fits.at(-1).bounds, regionBounds, 'activation fits the whole circle');
    const first = fits.length;
    context.updateDriverLocation(...center);
    render([]);
    assert.equal(fits.length, first, 'GPS and resending the same offers do not refit');
    mapEvents.dragstart();
    render([ride]);
    assert.equal(fits.length, first, 'wait during manual drag');
    mapEvents.dragend();
    assert.equal(fits.length, first+1, 'one fit after the drag for new visible offers');
    render([ride]);
    assert.equal(fits.length, first+1, 'same offers never fit again');
    context.setDirectionPin(true, null);
    render([]);
    assert.equal(fits.length, first+1,'wait during address-pin picking');
    context.setDirectionPin(false, null);
    assert.equal(fits.length, first+2,'ending address selection flushes the queued fit without another list update');
    render([ride]);
    assert.equal(fits.length, first+3);
    const sent = selections.length;
    render([{...ride,regionUnverified:true}]);
    assert.equal(fits.length, first+3,'metadata does not change the visible set');
    const unverified = overlays.filter(o=>o.options?.icon?.html?.includes('Não verificada')).at(-1);
    assert(unverified, 'map labels a plotted unverified offer');
    unverified.events.click();
    assert.equal(selections.length,sent,'an unverified offer cannot open inDrive');
    context.setRegionFilter(true, center, 1600, true);
    const handles = overlays.filter(o=>o.options?.draggable);
    assert.equal(handles.length,2,'only explicit edit creates handles');
    handles[0].setLatLng([-23.49,-46.69]);
    handles[0].events.drag();
    handles[0].events.dragend();
    assert.deepEqual(regionPreviews.at(-1),[-23.49,-46.69,1600]);
    context.setRegionFilter(true, [-23.49,-46.69], 1600, false);
    assert.equal(fits.at(-1).bounds,regionBounds,'confirmed center fits again');
    const previousFits = fits.length;
    const previousInvalidations = invalidations;
    windowEvents.resize();
    assert.equal(invalidations, previousInvalidations + 1, 'resize always invalidates the Leaflet viewport');
    assert.equal(fits.length, previousFits + 1, 'resize fits the active circle in automatic viewport mode');
    assert.equal(fits.at(-1).bounds, regionBounds);
    inputEvents.wheel();
    wheelTimers.splice(0).forEach(fn => fn());
    windowEvents.resize();
    render([ride]);
    assert.equal(fits.length, previousFits + 1, 'wheel zoom survives resize and unchanged offers');
    render([{...ride, price:22}]);
    assert.equal(fits.length, previousFits + 2, 'a different visible offer allows framing again');
    windowEvents.resize();
    assert.equal(fits.length, previousFits + 3, 'resize fits after a relevant update has restored automatic mode');
    mapEvents.zoomstart();
    windowEvents.resize();
    inputEvents.touchstart({touches:[{},{}]});
    inputEvents.touchend({touches:[]});
    mapEvents.zoomend();
    assert.equal(fits.length, previousFits + 3, 'a deferred resize must not override a manual pinch');
}
function strictGeometryTests() {
    new vm.Script(geometry).runInContext(context);
    const center = [0,0];
    assert(context.regionGeometryInside(center, 2000, [[0,0],[0.01,0.01]]));
    assert(!context.regionGeometryInside(center, 2000, [[0,0],[0.02,0],[0.01,0.01]]));
    assert(!context.regionGeometryInside(center, 2000, [[0,0],[NaN,0]]));
    assert(!context.regionGeometryInside(center, 2000, [[0,0]]));
    assert(!context.regionGeometryInside([0,0], 13000000, [[0,95],[0,-95]]), 'segment crosses the excluded antipode although vertices fit');
}
async function strictBatchTests() {
    const row={regionId:3,pickup:'Rua Ametista 1',dropoff:'Rua Marfim 1',price:13,pLat:0.001,pLng:0.001,dLat:0.002,dLng:0.001};
    const flush=()=>new Promise(resolve=>setImmediate(resolve));
    const response=(coords)=>({json:async()=>({routes:[{geometry:{coordinates:coords}}]})});
    const B={...row,regionId:4,dLat:.003}; const C={...row,regionId:5,dLat:.004}; const D={...row,regionId:6,dLat:.005};
    const clean=JSON.stringify([row]);
    context.updateMultiRouteMap('[]');
    const before=overlays.length;
    delayRoute=[];
    context.verifyRegionGeometry('old',[0,0],2000,JSON.stringify([row,B]));
    context.verifyRegionGeometry('next',[0,0],2000,JSON.stringify([C,row]));
    assert.equal(delayRoute.length,3, 'A shares its single request across B/C replacement');
    assert.equal(overlays.length,before,'no pins or tracks while geometry is unverified');
    delayRoute[0](response([[.001,.001],[.001,.002]]));
    await flush();
    assert.deepEqual(proofResults.at(-1),['next',{inside:[3],pending:true,retry:false}], 'A is ready while C is still pending');
    assert.equal(overlays.length,before,'wait for native batch commit before exposing the offer');
    context.commitRegionGeometry('old',[3]);
    assert.equal(overlays.length,before);
    context.commitRegionGeometry('next',[3]);
    assert.equal(overlays.length,before+3);
    assert.equal(delayRoute.length,3,'approved line uses already fetched geometry');
    context.verifyRegionGeometry('newer',[0,0],2000,JSON.stringify([D,row]));
    assert.deepEqual(proofResults.at(-1),['newer',{inside:[3],pending:true,retry:false}], 'A remains accepted as C is replaced');
    const prevFits=fits.length;
    context.commitRegionGeometry('newer',[3]);
    assert.equal(fits.length,prevFits,'same effective visible set does not fit again');
    context.verifyRegionGeometry('gone',[0,0],2000,JSON.stringify([D]));
    assert.deepEqual(proofResults.at(-1),['gone',{inside:[],pending:true,retry:false}], 'A disappears when no longer captured');
    context.commitRegionGeometry('gone',[3]);
    context.verifyRegionGeometry('other-radius',[0,0],1800,JSON.stringify([row]));
    assert.deepEqual(proofResults.at(-1),['other-radius',{inside:[],pending:true,retry:false}], 'range change does not reuse old verdict');
    await flush();
    assert.deepEqual(proofResults.at(-1),['other-radius',{inside:[3],pending:false,retry:false}]);
    context.commitRegionGeometry('other-radius',[3]);
    context.updateMultiRouteMap('[]');
    const newer=JSON.stringify([{...row,dLat:.003}]);
    context.verifyRegionGeometry('outside',[0,0],2000,newer);
    delayRoute[1](response([[.001,.001],[.03,.03],[.001,.003]]));
    await flush();
    assert.deepEqual(proofResults.at(-1),['outside',{inside:[],pending:false,retry:false}]);
    context.commitRegionGeometry('outside',[3]);
    assert.equal(overlays.length,before+6,'native IDs cannot expose a geometry the batch rejected');
    delayRoute=null;
}
async function immediateRegionProjectionTests() {
    const offer = (id, lat, price) => ({regionId:id,pickup:'Rua Teste '+id,dropoff:'Rua Destino '+id,
        price,pLat:lat,pLng:.001,dLat:lat+.001,dLng:.001});
    const A=offer('a',.006,11), B=offer('b',.008,22), C=offer('c',.010,33);
    const response = r => ({json: async()=>({routes:[{geometry:{coordinates:[[r.pLng,r.pLat],[r.dLng,r.dLat]]}}]})});
    const flush=()=>new Promise(resolve=>setImmediate(resolve));
    const markers=()=>[...activeOverlays].filter(l=>l.kind==='marker' && l.options.icon.html.includes('ride-marker-container'));
    context.updateMultiRouteMap('[]');
    delayRoute=[];
    context.verifyRegionGeometry('batch-a',[0,0],2000,JSON.stringify([A,B]));
    delayRoute[0](response(A)); delayRoute[1](response(B));
    await flush();
    context.commitRegionGeometry('batch-a',['a','b']);
    assert.equal(markers().length,2);
    const removed=markers()[0];
    context.retainRegionGeometry(['b']);
    assert.equal(markers().length,1,'obsolete route is removed immediately before new geometry is requested');
    assert.match(markers()[0].options.icon.html,/22,00/);
    assert.match(markers()[0].options.icon.html,/#00E5FF/,'survivor becomes first color, matching its new card index');
    const sent=selections.length;
    removed.events.click();
    assert.equal(selections.length,sent,'removed marker cannot open an old ride');
    context.verifyRegionGeometry('batch-b',[0,0],2000,JSON.stringify([C,B]));
    assert.equal(markers().length,1,'verified survivor remains while C is pending');
    context.retainRegionGeometry([]);
    assert.equal(markers().length,0,'all removed clears immediately');
    context.verifyRegionGeometry('batch-empty',[0,0],2000,'[]');
    delayRoute[2](response(C));
    await flush();
    context.commitRegionGeometry('batch-b',['c','b']);
    assert.equal(markers().length,0,'late prior proof cannot resurrect removed offers');
    delayRoute=null;
    console.log('Immediate region projection tests passed: remove/reorder, retain survivor, clear all, reject late proof.');
}

async function independentRouteTests() {
    const offer = (id, lat, price) => ({pickup:'Rua Independente '+id,dropoff:'Rua Destino '+id,
        price,pLat:lat,pLng:-46,dLat:lat-.001,dLng:-46.01});
    const A=offer('A',-23.101,11), B=offer('B',-23.201,22), C=offer('C',-23.301,33);
    const D=offer('D',-23.401,44);
    const response = r => ({json: async()=>({routes:[{geometry:{coordinates:[[r.pLng,r.pLat],[r.dLng,r.dLat]]}}]})});
    const flush=()=>new Promise(resolve=>setImmediate(resolve));
    const render=rows=>context.updateMultiRouteMap(JSON.stringify(rows));
    const lineFor=r=>[...activeOverlays].find(l=>l.kind==='line' && l.latlngs?.[0]?.[0]===r.pLat);
    context.setRegionFilter(false, null, 0, false);
    render([]);
    delayRoute=[];
    render([A,B,C]);
    assert.equal(delayRoute.length,3,'start all requests concurrently');
    delayRoute[2](response(C)); await flush();
    const firstC=lineFor(C); assert(firstC,'C is visible before A and B finish');
    render([A,B,C]);
    assert.strictEqual(lineFor(C),firstC,'an unrelated refresh never removes the completed line');
    render([D,B,C]);
    assert.strictEqual(lineFor(C),firstC,'new top offer must not erase unrelated completed route');
    assert.equal(delayRoute.length,4,'retain pending B and cached C instead of re-requesting');
    delayRoute[1](response(B)); await flush();
    assert(lineFor(B),'B can finish while replacement D remains pending');
    delayRoute[0](response(A)); await flush();
    assert(!lineFor(A),'removed prior offer cannot resurrect after its response');
    const oldColorC=firstC.options.color;
    render([C,D,B]);
    const movedC=lineFor(C);
    assert(movedC,'reordering reuses completed geometry synchronously');
    assert.notEqual(movedC.options.color,oldColorC,'moved route uses current card color');
    const clickCount=selections.length;
    assert.strictEqual(movedC,firstC,'completed geometry survives changed rank without re-adding a line');
    firstC.events.click();
    assert.equal(selections.length,clickCount+1,'retained layer is updated to new rank and same identity');
    movedC.events.click();
    assert.equal(selections.at(-1).price,C.price);
    delayRoute[3](response(D)); await flush();
    assert(lineFor(D),'replacement finishes without waiting for old A');
    const unchangedB=lineFor(B), changedC={...C, price:35};
    render([changedC,D,B]);
    const repriced=lineFor(changedC);
    assert(repriced,'price change reuses completed geometry without blanking the line');
    assert.equal(delayRoute.length,4,'price-only change cannot trigger another street lookup');
    assert.strictEqual(lineFor(B),unchangedB,'price-only change leaves other routes intact');
    assert.match(repriced.tooltip,/35,00/);
    repriced.events.click(); assert.equal(selections.at(-1).price,35,'updated price identifies the live offer');
    const beforeStaleClicks=selections.length, stableD=lineFor(D);
    context.setUncertainRidePresence([[changedC.pickup,changedC.dropoff,changedC.price]]);
    assert.strictEqual(lineFor(changedC),repriced,'uncertain presence keeps completed map geometry');
    assert.equal(repriced.options.dashArray,'8 8','only uncertain route is dashed');
    assert.equal(unchangedB.options.dashArray,null);
    assert.equal(stableD.options.dashArray,null);
    repriced.events.click();
    assert.equal(selections.length,beforeStaleClicks,'uncertain route is non-actionable');
    for(let i=0;i<3;i++) render([changedC,D,B]);
    assert.strictEqual(lineFor(B),unchangedB);
    assert.strictEqual(lineFor(D),stableD);
    assert.equal(delayRoute.length,4,'presence-only refresh cannot issue street queries');
    context.setUncertainRidePresence([]);
    assert.strictEqual(lineFor(changedC),repriced,'confirmation restores style without recreating route');
    assert.equal(repriced.options.dashArray,null);
    repriced.events.click();
    assert.equal(selections.length,beforeStaleClicks+1);
    render([]); assert.equal([...activeOverlays].filter(l=>l.kind==='line').length,0);
    // Bad route response may not delay healthy offers.
    const E=offer('E',-23.501,55), F=offer('F',-23.601,66);
    delayRoute=[]; render([E,F]);
    delayRoute[1](response(F)); await flush();
    assert(lineFor(F));
    delayRoute[0]({json: async()=>({routes:[]})}); await flush();
    assert(lineFor(F) && !lineFor(E),'failure cannot erase another route');
    const movedF=lineFor(F);
    render([E,F]);
    assert.strictEqual(lineFor(F),movedF,'healthy route persists during retry of failed peer');
    render([]); delayRoute=null;
    console.log('Independent route tests passed: parallel completion, refresh, replacement, reorder, stale result and isolated failure.');
}

// The temporary Android CI job captures synthetic JSON emitted by the real
// Kotlin parser / queue / presence contract replay. No production telemetry.
async function nativeOfferAgeReplay() {
    const fixturePath=process.env.OFFER_AGE_TRACE;
    if(!fixturePath) return;
    const trace=JSON.parse(fs.readFileSync(fixturePath,'utf8'));
    const flush=()=>new Promise(resolve=>setImmediate(resolve));
    context.setRegionFilter(false,null,0,false);
    context.updateMultiRouteMap('[]');
    delayRoute=[];
    const lineFor=lat=>[...activeOverlays].find(l=>l.kind==='line' && Math.abs((l.latlngs?.[0]?.[0]??0)-lat)<.000001);
    const endpoints=[-23.100,-23.110,-23.120,-23.130];
    const resolved=new Set();
    let oldA,oldC;
    const response=lat=>({json:async()=>({routes:[{geometry:{coordinates:[[-46.10,lat],[-46.105,lat-.005]]}}]})});
    for(const frame of trace){
        context.updateMultiRouteMap(JSON.stringify(frame.map));
        // A, B and C have separate delayed geocode + street-routing results.
        for(const [i,at] of [3500,8500,5200,22000].entries()) {
            if(frame.at>=at && delayRoute[i] && !resolved.has(i)){
                delayRoute[i](response(endpoints[i])); resolved.add(i); await flush();
            }
        }
        if(frame.at>=3500){
            assert(lineFor(endpoints[0]),'native replay lost A at '+frame.at+' '+frame.reason);
            if(oldA) assert.strictEqual(lineFor(endpoints[0]),oldA,'A geometry rebuilt at '+frame.at);
            oldA=lineFor(endpoints[0]);
        }
        if(frame.at>=5200){
            const next=lineFor(endpoints[2]);
            if(frame.reason==='absence-deadline' && !frame.map.some(r=>r.pickup.includes('Lilas'))) {
                assert(!next,'expired C must be absent from map'); oldC=null; continue;
            }
            assert(next,'native replay lost C at '+frame.at+' '+frame.reason);
            // A confirmed reorder changes C color, not its geometry availability.
            if(oldC) assert.strictEqual(next,oldC,'C geometry rebuilt at '+frame.at);
            oldC=next;
        }
        if(frame.at>=21000) assert(!lineFor(endpoints[1]),'removed B resurrected');
    }
    assert.equal(delayRoute.length,4,'age-only frames must not restart street-route requests');
    assert.equal(resolved.size,4);
    context.updateMultiRouteMap('[]'); delayRoute=null;
    console.log('Native synthetic age replay: 33 seconds, two partial cycles, distinct same-price offers, parallel delayed routes and confirmed reorder.');
}

async function nativeSwipeIsolationReplay() {
    if(!process.env.SWIPE_ISOLATION_TRACE) return;
    const trace=JSON.parse(fs.readFileSync(process.env.SWIPE_ISOLATION_TRACE,'utf8'));
    assert(trace.some(frame=>frame.reason==='equivalent-address-partial'));
    assert(trace.some(frame=>frame.reason==='equivalent-address-final'));
    const flush=()=>new Promise(resolve=>setImmediate(resolve));
    context.setRegionFilter(false,null,0,false);
    context.updateMultiRouteMap('[]');
    delayRoute=[];
    const lineFor=lat=>[...activeOverlays].find(l=>l.kind==='line' && Math.abs((l.latlngs?.[0]?.[0]??0)-lat)<.000001);
    const lats=[-23.2,-23.21,-23.22], initialLines=[];
    for(const frame of trace) {
        context.updateMultiRouteMap(JSON.stringify(frame.map));
        assert.equal(delayRoute.length,3,'no extra route request after swipe/reproof/absence at '+frame.at);
        if(frame.reason==='initial') {
            for(const [i,resolve] of delayRoute.entries()){
                const lat=lats[i];
                resolve({json:async()=>({routes:[{geometry:{coordinates:[[-46.2,lat],[-46.205,lat-.005]]}}]})});
            }
            await flush();
            lats.forEach(lat=>initialLines.push(lineFor(lat)));
            assert(initialLines.every(Boolean));
        }
        assert(frame.map.every(row=>!row.analysisPending),'analyzed card became pending');
        assert.strictEqual(lineFor(lats[0]),initialLines[0]);
        assert.strictEqual(lineFor(lats[1]),initialLines[1]);
        if(frame.reason==='confirmed-tail-removal') assert(!lineFor(lats[2]),'real tail removal not reflected');
        else assert.strictEqual(lineFor(lats[2]),initialLines[2]);
    }
    context.updateMultiRouteMap('[]');
    delayRoute=null;
    console.log('Native synthetic swipe: all three drawn lines immutable through repeated clipped reads, return and equivalent OCR addresses; only real tail removal retires its own layer.');
}

async function nativeLogicalSessionReplay() {
    if(!process.env.LOGICAL_SESSION_TRACE) return;
    const trace=JSON.parse(fs.readFileSync(process.env.LOGICAL_SESSION_TRACE,'utf8'));
    const flush=()=>new Promise(resolve=>setImmediate(resolve));
    context.setRegionFilter(false,null,0,false);
    context.updateMultiRouteMap('[]');
    delayRoute=[];
    const lineFor=lat=>[...activeOverlays].find(l=>l.kind==='line' && Math.abs((l.latlngs?.[0]?.[0]??0)-lat)<.000001);
    const lats=[-23.4,-23.41], replacementLats=[-23.42,-23.43], initial=[];
    let replaced=false;
    for(const frame of trace) {
        context.updateMultiRouteMap(JSON.stringify(frame.map));
        context.setUncertainRidePresence(frame.map.slice(frame.physicalProved).map(r=>[r.pickup,r.dropoff,r.price]));
        if(frame.reason==='initial') {
            assert.equal(delayRoute.length,2);
            for(const [i,resolve] of delayRoute.entries()){
                const lat=lats[i];
                resolve({json:async()=>({routes:[{geometry:{coordinates:[[-46.4,lat],[-46.405,lat-.005]]}}]})});
            }
            await flush();
            lats.forEach(lat=>initial.push(lineFor(lat)));
            assert(initial.every(Boolean));
        }
        if(frame.reason==='new-roster-confirmed') {
            replaced=true;
            assert(lats.every(lat=>!lineFor(lat)),'positively replaced old roster must retire');
            assert.equal(delayRoute.length,4,'only two genuinely new routes need geometry');
            delayRoute[2]({json:async()=>({routes:[{geometry:{coordinates:[[-46.4,replacementLats[0]],[-46.405,replacementLats[0]-.005]]}}]})});
            await flush(); assert(lineFor(replacementLats[0])); assert(!lineFor(replacementLats[1]));
            delayRoute[3]({json:async()=>({routes:[{geometry:{coordinates:[[-46.4,replacementLats[1]],[-46.405,replacementLats[1]-.005]]}}]})});
            await flush(); assert(replacementLats.every(lat=>lineFor(lat)));
            assert.equal(frame.confirmed,2);
        } else if(frame.reason==='confirmed-list-empty') {
            assert([...lats,...replacementLats].every(lat=>!lineFor(lat)));
            assert.equal(frame.confirmed,0);
        } else {
            assert.equal(frame.confirmed,2);
            lats.forEach((lat,i)=>assert.strictEqual(lineFor(lat),initial[i],frame.reason+' removed or rebuilt ride '+i));
        }
        assert.equal(delayRoute.length,replaced?4:2,'physical/window lifecycle transition must not restart route requests');
    }
    assert(trace.some(f=>f.reason==='detail'));
    assert(trace.some(f=>f.reason==='physical-resize-unknown'));
    assert(trace.some(f=>f.reason==='partial-return'));
    assert(trace.some(f=>f.reason==='new-roster-pending') && replaced);
    context.setUncertainRidePresence([]);
    context.updateMultiRouteMap('[]');
    delayRoute=null;
    console.log('Native synthetic logical session: modal/resize/unknown/return preserve prepared layers; two distinct current proofs replace genuinely new roster, and explicit list empty removes it.');
}


async function nativeLogicalPrefixReplay() {
    if(!process.env.LOGICAL_PREFIX_TRACE) return;
    const trace=JSON.parse(fs.readFileSync(process.env.LOGICAL_PREFIX_TRACE,'utf8'));
    const flush=()=>new Promise(resolve=>setImmediate(resolve));
    context.setRegionFilter(false,null,0,false); context.updateMultiRouteMap('[]'); delayRoute=[];
    const lats=[-23.49,-23.50,-23.51,-23.52], initial=[];
    const lineFor=lat=>[...activeOverlays].find(l=>l.kind==='line' && Math.abs((l.latlngs?.[0]?.[0]??0)-lat)<.000001);
    const result=lat=>({json:async()=>({routes:[{geometry:{coordinates:[[-46.49,lat],[-46.495,lat-.005]]}}]})});
    let newD;
    for(const frame of trace) {
        context.updateMultiRouteMap(JSON.stringify(frame.map));
        context.setUncertainRidePresence(frame.map.filter(r=>!r.fresh).map(r=>[r.pickup,r.dropoff,r.price]));
        if(frame.reason==='initial') {
            assert.equal(delayRoute.length,3);
            for(let i=0;i<3;i++) delayRoute[i](result(lats[i]));
            await flush(); lats.slice(0,3).forEach(lat=>initial.push(lineFor(lat)));
            assert(initial.every(Boolean));
        }
        if(['initial','suspended','first-proof'].includes(frame.reason)) {
            assert.equal(delayRoute.length,3);
            lats.slice(0,3).forEach((lat,i)=>assert.strictEqual(lineFor(lat),initial[i]));
        } else if(frame.reason==='prefix-proven' || frame.reason==='restore-first') {
            assert.equal(frame.map.length,3);
            assert.equal(delayRoute.length,4);
            assert(!lineFor(lats[0]),'hidden historical alternative is not an active slot');
            assert.strictEqual(lineFor(lats[1]),initial[1],'reordered B keeps its line');
            assert.strictEqual(lineFor(lats[2]),initial[2],'uncertain C keeps known historical line');
            assert.equal(initial[2].options.dashArray,'8 8','historical C remains visibly uncertain');
            if(!newD) { delayRoute[3](result(lats[3])); await flush(); newD=lineFor(lats[3]); assert(newD); }
            assert.strictEqual(lineFor(lats[3]),newD);
        } else if(frame.reason==='restore-complete') {
            assert.equal(frame.map.length,3);
            assert.equal(delayRoute.length,4,'restored known address uses cached street geometry');
            assert(lineFor(lats[0]),'A returns only after fresh full roster proof');
            assert.strictEqual(lineFor(lats[1]),initial[1]); assert.strictEqual(lineFor(lats[3]),newD);
            assert(!lineFor(lats[2]));
        }
    }
    context.setUncertainRidePresence([]);context.updateMultiRouteMap('[]');delayRoute=null;
    console.log('Native reordered prefix: current B/D precede bounded historical C; B/C layers preserved, D alone queried, A restored from cached geometry after complete proof.');
}

selectionTests().then(viewportTests).then(regionTests).then(strictGeometryTests).then(strictBatchTests).then(immediateRegionProjectionTests).then(independentRouteTests).then(nativeOfferAgeReplay).then(nativeSwipeIsolationReplay).then(nativeLogicalSessionReplay).then(nativeLogicalPrefixReplay).catch(error => { console.error(error); process.exitCode = 1; });
