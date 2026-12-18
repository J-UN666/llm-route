(function () {
  'use strict';

  const {MapCanvas, pathPolyline, project, roundRect, gcjToWgs84, wgs84ToGcj02} = window.MapEngine;
  const campus = window.__CAMPUS_DATA__;
  const OVERRIDE_KEY = 'zhixing.web.map-override.v1';

  const APPLE_COLORS = {
    light: {
      CAMPUS_WALK: '#248a3d',
      WALK: '#007aff',
      METRO: '#af52de',
      SUBWAY: '#af52de',
      BUS: '#ff9500',
      RAILWAY: '#5856d6',
      TAXI: '#ff9f0a',
      casing: '#ffffff',
      campusFill: '#dff0dc',
      campusStroke: '#8ab08e',
      roadCasing: '#d9d5cb',
      roadFill: '#ffffff',
      buildingFill: '#ebe7de',
      buildingStroke: '#cec8ba',
      canvasBg: '#f4f3ee',
      grid: 'rgba(170, 166, 155, 0.16)',
      markerBg: 'rgba(255, 255, 255, 0.95)',
      gateText: '#1c1c1e'
    },
    dark: {
      CAMPUS_WALK: '#30d158',
      WALK: '#0a84ff',
      METRO: '#bf5af2',
      SUBWAY: '#bf5af2',
      BUS: '#ff9f0a',
      RAILWAY: '#7d7aff',
      TAXI: '#ffd60a',
      casing: '#11141c',
      campusFill: '#1a2c25',
      campusStroke: '#385c4d',
      roadCasing: '#12161e',
      roadFill: '#323a4b',
      buildingFill: '#252c3b',
      buildingStroke: '#3c465d',
      canvasBg: '#161920',
      grid: 'rgba(130, 145, 175, 0.07)',
      markerBg: 'rgba(28, 32, 42, 0.94)',
      gateText: '#f2f5fa'
    }
  };

  const MAPLIBRE_STYLES = {
    light: 'https://tiles.openfreemap.org/styles/positron',
    dark: 'https://tiles.openfreemap.org/styles/dark'
  };

  const AMAP_STYLES = {
    light: 'amap://styles/whitesmoke',
    dark: 'amap://styles/dark'
  };

  function decodeCityBasemap(data) {
    const {origin, precision} = data;
    const decode = lines => lines.map(line => {
      let longitude = origin[0] * precision;
      let latitude = origin[1] * precision;
      const points = [];
      for (let i = 0; i < line.length; i += 2) {
        longitude += line[i];
        latitude += line[i + 1];
        points.push(project(longitude / precision, latitude / precision));
      }
      return points;
    });
    return {
      roads: decode(data.roads),
      expressways: decode(data.expressways),
      waterways: decode(data.waterways),
      labels: data.labels.map(([name, longitude, latitude, rank]) =>
        ({name, rank, ...project(longitude, latitude)}))
    };
  }

  const cityBasemap = fetch(new URL('data/chengdu-basemap.json', location.href))
    .then(response => response.ok ? response.json() : null)
    .then(data => data ? decodeCityBasemap(data) : null)
    .catch(() => null);

  /* -------------------- Shared Geometry Helpers -------------------- */

  function coordinates(lng, lat, system, targetSystem) {
    if (!Number.isFinite(lng) || !Number.isFinite(lat) || Math.abs(lng) > 180 || Math.abs(lat) >= 85) return null;
    const kind = (system || '').replace(/-/g, '').toUpperCase();
    if (kind === 'WGS84') return targetSystem === 'GCJ-02' ? wgs84ToGcj02(lng, lat) : [lng, lat];
    if (kind === 'GCJ02') return targetSystem === 'WGS84' ? gcjToWgs84(lng, lat) : [lng, lat];
    return null;
  }

  function routePaths(geometry, system, targetSystem) {
    if (!Array.isArray(geometry?.coordinates)) return [];
    const paths = [];
    const lines = geometry.type === 'MultiLineString' ? geometry.coordinates : [geometry.coordinates];
    for (const line of lines) {
      if (!Array.isArray(line)) continue;
      let path = [];
      for (const pair of line) {
        const point = Array.isArray(pair) ? coordinates(pair[0], pair[1], system, targetSystem) : null;
        if (point) path.push(point);
        else {
          if (path.length > 1) paths.push(path);
          path = [];
        }
      }
      if (path.length > 1) paths.push(path);
    }
    return paths;
  }

  function extractPlanData(plan, section, targetSystem, theme) {
    const accessible = document.documentElement.hasAttribute('data-color-access');
    const dark = theme === 'dark';
    const ride = dark ? '#FFBD70' : '#963F00';
    const P = accessible ? {
      CAMPUS_WALK: dark ? '#79CEFF' : '#005A91',
      WALK: dark ? '#D7B5FF' : '#623A91',
      BUS: ride, METRO: ride, SUBWAY: ride, RAILWAY: ride, TAXI: ride
    } : APPLE_COLORS[theme] || APPLE_COLORS.light;
    const traces = [];
    const markers = [];
    let missingGeometry = 0;
    if (!plan) return {traces, markers, missingGeometry};

    const ordered = [...(plan.segments || [])].sort((a, b) => a.sequence - b.sequence);
    const visible = section === 'all' ? ordered
      : ordered.filter(step => (step.mode === 'CAMPUS_WALK') === (section === 'campus'));

    const addMarker = (role, label, point, system, color) => {
      if (accessible) {
        const prefix = role.startsWith('on-') ? '上车' : role.startsWith('off-') ? '下车'
          : {origin: '起点', destination: '终点', gate: '校门'}[role];
        if (prefix && prefix !== label) label = prefix + ' · ' + label;
        if (role === 'destination') color = ride;
        if (role === 'gate') color = P.WALK;
      }
      const coord = point && coordinates(point.longitude, point.latitude, point.coordinateSystem || system, targetSystem);
      if (!coord) return;
      const existing = markers.find(m => m.label === label &&
        m.coord.every((value, index) => value.toFixed(6) === coord[index].toFixed(6)));
      if (!existing) {
        markers.push({role, label, coord, color});
      } else if (role === 'destination' && existing.role.startsWith('off-')) {
        Object.assign(existing, {role, color});
      }
    };

    const campusStep = ordered.find(step => step.mode === 'CAMPUS_WALK');
    const cityStart = section === 'all' && !plan.gateExitPoint
      ? plan.originPoint || ordered[0]?.fromPoint : null;
    const lastStep = ordered[ordered.length - 1];
    if (section !== 'city') {
      const origin = campusStep?.fromPoint || cityStart;
      addMarker('origin', origin?.name || (campusStep ? '校园起点' : '城市起点'), origin,
        campusStep?.coordinateSystem || ordered[0]?.coordinateSystem, P.CAMPUS_WALK);
    }
    if (plan.gateExitPoint) {
      addMarker('gate', plan.gateExitPoint.name || '校门', plan.gateExitPoint,
        campusStep?.coordinateSystem, '#ff9500');
    }

    for (const step of visible) {
      const geometry = step.geometry;
      const cs = geometry?.coordinateSystem || step.coordinateSystem;
      const paths = routePaths(geometry, cs, targetSystem);
      if (!paths.length) missingGeometry++;
      else {
        traces.push({
          mode: step.mode,
          dashed: step.mode === 'CAMPUS_WALK' || step.mode === 'WALK',
          color: P[step.mode] || P.WALK,
          paths
        });
      }
      if (section !== 'campus' && !['CAMPUS_WALK', 'WALK', 'TAXI', 'TAXI_WAIT'].includes(step.mode)) {
        addMarker(`on-${step.sequence}`, step.boardingStation || step.fromPoint?.name || '上车站',
          step.fromPoint, step.coordinateSystem, P[step.mode] || P.METRO);
        addMarker(`off-${step.sequence}`, step.alightingStation || step.toPoint?.name || '下车站',
          step.toPoint, step.coordinateSystem, P[step.mode] || P.METRO);
      }
    }

    if (section !== 'campus') {
      addMarker('destination', plan.destinationPoint?.name || '目的地',
        plan.destinationPoint || lastStep?.toPoint, lastStep?.coordinateSystem, '#ff3b30');
    }
    return {traces, markers, missingGeometry};
  }

  function buildCampusGeoJson() {
    const grounds = {
      type: 'FeatureCollection',
      features: campus.boundary?.[0] ? [{
        type: 'Feature',
        properties: {kind: 'campus'},
        geometry: {type: 'Polygon', coordinates: [campus.boundary[0]]}
      }] : []
    };
    const roads = {
      type: 'FeatureCollection',
      features: (campus.roads || []).map(r => ({
        type: 'Feature',
        properties: {kind: r[1] || 'path'},
        geometry: {type: 'LineString', coordinates: r[0]}
      }))
    };
    const buildings = {
      type: 'FeatureCollection',
      features: (campus.buildings || []).map(b => ({
        type: 'Feature',
        properties: {name: b.n || '', category: b.c || 'default'},
        geometry: {type: 'Polygon', coordinates: [b.r]}
      }))
    };
    return {grounds, roads, buildings};
  }

  function createApplePinEl(marker) {
    const below = marker.role === 'gate' || marker.role.startsWith('off-');
    const wrap = document.createElement('div');
    wrap.className = below ? 'apple-pin apple-pin-below' : 'apple-pin';
    const dot = document.createElement('span');
    dot.className = 'apple-pin-dot';
    dot.style.setProperty('--pin-color', marker.color);
    const pill = document.createElement('span');
    pill.className = 'apple-pin-pill';
    const micro = document.createElement('span');
    micro.className = 'apple-pin-micro';
    micro.style.background = marker.color;
    pill.append(micro, document.createTextNode(marker.label));
    if (below) wrap.append(dot, pill);
    else wrap.append(pill, dot);
    return wrap;
  }

  function createGatePinEl(name) {
    const el = document.createElement('div');
    el.className = 'apple-gate-pill';
    const dot = document.createElement('span');
    dot.className = 'apple-gate-dot';
    el.append(dot, document.createTextNode(name));
    return el;
  }

  function readMapMode() {
    try {
      const mode = JSON.parse(sessionStorage.getItem(OVERRIDE_KEY))?.mode;
      return mode === 'maplibre' || mode === 'offline' ? mode : 'default';
    } catch {}
    return 'default';
  }

  /* -------------------- Engine 1: AMap JS API 2.0 WebGL -------------------- */

  let loadedAmapKey = null;
  let amapLoadPromise = null;

  function loadAmapSdk(key, securityConfig) {
    if (window.AMap && loadedAmapKey === key) return Promise.resolve(window.AMap);
    if (amapLoadPromise && loadedAmapKey === key) return amapLoadPromise;
    loadedAmapKey = key;
    window._AMapSecurityConfig = securityConfig;
    amapLoadPromise = new Promise((resolve, reject) => {
      const old = document.getElementById('amap-sdk-script');
      if (old) old.remove();
      const script = document.createElement('script');
      script.id = 'amap-sdk-script';
      script.async = true;
      script.src = `https://webapi.amap.com/maps?v=2.0&key=${encodeURIComponent(key)}`;
      const timer = setTimeout(() => reject(new Error('AMAP_LOAD_TIMEOUT')), 10000);
      script.onload = () => {
        clearTimeout(timer);
        if (window.AMap) resolve(window.AMap);
        else reject(new Error('AMAP_SDK_EMPTY'));
      };
      script.onerror = () => {
        clearTimeout(timer);
        reject(new Error('AMAP_LOAD_ERROR'));
      };
      document.head.appendChild(script);
    }).catch(error => {
      amapLoadPromise = null;
      throw error;
    });
    return amapLoadPromise;
  }

  class AMapDriver {
    constructor(host, theme, getPadding) {
      this.host = host;
      this.theme = theme;
      this.getPadding = getPadding;
      this.map = null;
      this.campusOverlays = [];
      this.gateMarkers = [];
      this.routeOverlays = [];
      this.campusBounds = null;
    }

    async init(key, securityConfig) {
      const AMap = await loadAmapSdk(key, securityConfig);
      const centerGcj = wgs84ToGcj02(103.9825, 30.7662);
      this.map = new AMap.Map(this.host, {
        viewMode: '2D',
        zoom: 15.2,
        zooms: [9, 20],
        center: centerGcj,
        mapStyle: AMAP_STYLES[this.theme] || AMAP_STYLES.light,
        features: ['bg', 'road', 'building', 'point'],
        showLabel: true,
        resizeEnable: true
      });
      await new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error('AMAP_MAP_TIMEOUT')), 6500);
        const finish = () => {
          clearTimeout(timer);
          resolve();
        };
        this.map.on('complete', finish);
      });
      if (!this.map) return;
      this.buildCampusOverlays(AMap);
      this.map.on('zoomend', () => this.syncGateVisibility());
      this.syncGateVisibility();
    }

    buildCampusOverlays(AMap) {
      const P = APPLE_COLORS[this.theme] || APPLE_COLORS.light;
      if (campus.boundary?.[0]) {
        const ring = campus.boundary[0].map(([lng, lat]) => wgs84ToGcj02(lng, lat));
        const poly = new AMap.Polygon({
          path: ring,
          fillColor: this.theme === 'dark' ? '#30d158' : '#34c759',
          fillOpacity: this.theme === 'dark' ? 0.14 : 0.10,
          strokeColor: P.campusStroke,
          strokeWeight: 1.6,
          strokeStyle: 'dashed',
          strokeDasharray: [6, 5],
          zIndex: 10,
          bubble: true
        });
        this.campusOverlays.push(poly);
        this.campusBounds = poly;
      }

      for (const gate of campus.gates || []) {
        const pt = wgs84ToGcj02(gate.x, gate.y);
        const marker = new AMap.Marker({
          position: pt,
          content: createGatePinEl(gate.n),
          anchor: 'bottom-center',
          offset: new AMap.Pixel(0, -4),
          zIndex: 40
        });
        this.gateMarkers.push({name: gate.n, marker});
      }

      this.map.add([...this.campusOverlays, ...this.gateMarkers.map(g => g.marker)]);
    }

    syncGateVisibility() {
      if (!this.map) return;
      const show = this.map.getZoom() >= 14.2;
      const activeGate = this.activeGateName || '';
      for (const item of this.gateMarkers) {
        if (show && item.name !== activeGate) item.marker.show();
        else item.marker.hide();
      }
    }

    setTheme(theme) {
      if (this.theme === theme) return;
      this.theme = theme;
      if (!this.map) return;
      const P = APPLE_COLORS[theme] || APPLE_COLORS.light;
      this.map.setMapStyle(AMAP_STYLES[theme] || AMAP_STYLES.light);
      if (this.campusBounds) {
        this.campusBounds.setOptions({
          fillColor: theme === 'dark' ? '#30d158' : '#34c759',
          fillOpacity: theme === 'dark' ? 0.12 : 0.09,
          strokeColor: P.campusStroke
        });
      }
      for (const poly of this.campusOverlays) {
        if (poly === this.campusBounds) continue;
        poly.setOptions({
          fillColor: P.buildingFill,
          fillOpacity: theme === 'dark' ? 0.44 : 0.46,
          strokeColor: P.buildingStroke
        });
      }
    }

    renderPlan(plan, section) {
      if (!this.map || !window.AMap) return {missingGeometry: 0};
      const AMap = window.AMap;
      if (this.routeOverlays.length) {
        this.map.remove(this.routeOverlays);
        this.routeOverlays = [];
      }
      const P = APPLE_COLORS[this.theme] || APPLE_COLORS.light;
      const {traces, markers, missingGeometry} = extractPlanData(plan, section, 'GCJ-02', this.theme);
      this.activeGateName = markers.find(m => m.role === 'gate')?.label || '';
      this.syncGateVisibility();

      for (const trace of traces) {
        for (const path of trace.paths) {
          const casing = new AMap.Polyline({
            path,
            strokeColor: P.casing,
            strokeOpacity: 0.92,
            strokeWeight: trace.dashed ? 8.5 : 10,
            lineJoin: 'round',
            lineCap: 'round',
            zIndex: 60
          });
          const line = new AMap.Polyline({
            path,
            strokeColor: trace.color,
            strokeOpacity: 0.98,
            strokeWeight: trace.dashed ? 5 : 6,
            strokeStyle: trace.dashed ? 'dashed' : 'solid',
            strokeDasharray: trace.dashed ? [8, 6] : undefined,
            lineJoin: 'round',
            lineCap: 'round',
            zIndex: 65
          });
          this.routeOverlays.push(casing, line);
        }
      }

      for (const marker of markers) {
        const below = marker.role === 'gate' || marker.role.startsWith('off-');
        const pin = new AMap.Marker({
          position: marker.coord,
          content: createApplePinEl(marker),
          anchor: below ? 'top-center' : 'bottom-center',
          offset: new AMap.Pixel(0, below ? -7 : 7),
          zIndex: below ? 78 : 82
        });
        this.routeOverlays.push(pin);
      }

      if (this.routeOverlays.length) this.map.add(this.routeOverlays);
      return {missingGeometry};
    }

    fit() {
      if (!this.map) return;
      const pad = this.getPadding();
      const targets = this.routeOverlays.length ? this.routeOverlays
        : (this.campusBounds ? [this.campusBounds] : []);
      if (targets.length) {
        // Use immediately=true so AMap 2.0 WebGL never stalls initial tile scheduling on an interrupted tween
        this.map.setFitView(targets, true, [pad.top, pad.bottom, pad.left, pad.right], 17.2);
        this.syncGateVisibility();
        requestAnimationFrame(() => {
          if (this.map) this.map.resize();
        });
      }
    }

    zoom(delta) {
      if (!this.map) return;
      const next = Math.max(9, Math.min(20, this.map.getZoom() + delta));
      this.map.setZoom(next, false);
    }

    destroy() {
      if (this.map) {
        try { this.map.destroy(); } catch {}
        this.map = null;
      }
      this.campusOverlays = [];
      this.gateMarkers = [];
      this.routeOverlays = [];
    }
  }

  /* -------------------- Engine 2: Built-in MapLibre GL JS WebGL -------------------- */

  class MapLibreDriver {
    constructor(host, theme, getPadding, onFailure) {
      this.host = host;
      this.theme = theme;
      this.getPadding = getPadding;
      this.onFailure = onFailure;
      this.map = null;
      this.campusGeo = buildCampusGeoJson();
      this.gateMarkers = [];
      this.routeMarkers = [];
      this.lastPlan = null;
      this.lastSection = 'campus';
    }

    init() {
      return new Promise((resolve, reject) => {
        if (!window.maplibregl) {
          reject(new Error('MAPLIBRE_UNAVAILABLE'));
          return;
        }
        const map = new window.maplibregl.Map({
          container: this.host,
          style: MAPLIBRE_STYLES[this.theme],
          center: [103.9825, 30.7662],
          zoom: 15.3,
          minZoom: 9,
          maxZoom: 19.5,
          attributionControl: false,
          dragRotate: false,
          pitchWithRotate: false
        });
        this.map = map;

        let loaded = false;
        const fail = (error) => {
          if (loaded) this.onFailure();
          else reject(error);
        };
        this.timer = setTimeout(() => fail(new Error('MAPLIBRE_LOAD_TIMEOUT')), 6500);
        map.once('load', () => {
          clearTimeout(this.timer);
          loaded = true;
          resolve();
        });
        map.on('style.load', () => {
          try {
            this.attachVectorLayers();
            this.applyRouteToLayers(this.lastPlan, this.lastSection);
          } catch (error) {
            fail(error);
          }
        });

        map.on('zoom', () => this.syncGateVisibility());
        map.on('error', ({error}) => fail(error));

        // Create gate DOM markers once
        for (const gate of campus.gates || []) {
          const marker = new window.maplibregl.Marker({
            element: createGatePinEl(gate.n),
            anchor: 'bottom'
          }).setLngLat([gate.x, gate.y]).addTo(map);
          this.gateMarkers.push({name: gate.n, marker});
        }
      });
    }

    attachVectorLayers() {
      if (!this.map) return;
      const map = this.map;
      const P = APPLE_COLORS[this.theme] || APPLE_COLORS.light;

      if (!map.getSource('campus-grounds')) {
        map.addSource('campus-grounds', {type: 'geojson', data: this.campusGeo.grounds});
        map.addLayer({
          id: 'campus-grounds-fill',
          type: 'fill',
          source: 'campus-grounds',
          paint: {'fill-color': P.campusFill, 'fill-opacity': this.theme === 'dark' ? 0.55 : 0.65}
        });
        map.addLayer({
          id: 'campus-grounds-line',
          type: 'line',
          source: 'campus-grounds',
          paint: {'line-color': P.campusStroke, 'line-width': 1.4, 'line-dasharray': [4, 3]}
        });
      }

      const detailMinZoom = 13.8;
      if (!map.getSource('campus-roads')) {
        map.addSource('campus-roads', {type: 'geojson', data: this.campusGeo.roads});
        map.addLayer({
          id: 'campus-roads-casing',
          type: 'line',
          source: 'campus-roads',
          minzoom: detailMinZoom,
          layout: {'line-cap': 'round', 'line-join': 'round'},
          paint: {
            'line-color': P.roadCasing,
            'line-width': ['interpolate', ['linear'], ['zoom'], 14, 1.8, 17, 6.5]
          }
        });
        map.addLayer({
          id: 'campus-roads-fill',
          type: 'line',
          source: 'campus-roads',
          minzoom: detailMinZoom,
          layout: {'line-cap': 'round', 'line-join': 'round'},
          paint: {
            'line-color': P.roadFill,
            'line-width': ['interpolate', ['linear'], ['zoom'], 14, 1.0, 17, 4.4]
          }
        });
      }

      if (!map.getSource('campus-buildings')) {
        map.addSource('campus-buildings', {type: 'geojson', data: this.campusGeo.buildings});
        map.addLayer({
          id: 'campus-buildings-fill',
          type: 'fill',
          source: 'campus-buildings',
          minzoom: 13.5,
          paint: {'fill-color': P.buildingFill, 'fill-opacity': 0.88}
        });
        map.addLayer({
          id: 'campus-buildings-outline',
          type: 'line',
          source: 'campus-buildings',
          minzoom: detailMinZoom,
          paint: {'line-color': P.buildingStroke, 'line-width': 1}
        });
      }

      if (!map.getSource('route-lines')) {
        map.addSource('route-lines', {type: 'geojson', data: {type: 'FeatureCollection', features: []}});
        map.addLayer({
          id: 'route-casing',
          type: 'line',
          source: 'route-lines',
          layout: {'line-cap': 'round', 'line-join': 'round'},
          paint: {'line-color': P.casing, 'line-width': 9.5, 'line-opacity': 0.94}
        });
        map.addLayer({
          id: 'route-solid',
          type: 'line',
          source: 'route-lines',
          filter: ['!=', ['get', 'dashed'], true],
          layout: {'line-cap': 'round', 'line-join': 'round'},
          paint: {'line-color': ['get', 'color'], 'line-width': 5.8}
        });
        map.addLayer({
          id: 'route-dashed',
          type: 'line',
          source: 'route-lines',
          filter: ['==', ['get', 'dashed'], true],
          layout: {'line-cap': 'round', 'line-join': 'round'},
          paint: {'line-color': ['get', 'color'], 'line-width': 4.8, 'line-dasharray': [1.6, 1.4]}
        });
      }
    }

    syncGateVisibility() {
      if (!this.map) return;
      const show = this.map.getZoom() >= 14.2;
      const activeGate = this.activeGateName || '';
      for (const item of this.gateMarkers) {
        item.marker.getElement().style.display = (show && item.name !== activeGate) ? '' : 'none';
      }
    }

    setTheme(theme) {
      if (this.theme === theme) return;
      this.theme = theme;
      if (!this.map) return;
      this.map.setStyle(MAPLIBRE_STYLES[theme], {diff: false});
    }

    renderPlan(plan, section) {
      this.lastPlan = plan;
      this.lastSection = section;
      return this.applyRouteToLayers(plan, section);
    }

    applyRouteToLayers(plan, section) {
      for (const m of this.routeMarkers) m.remove();
      this.routeMarkers = [];

      const {traces, markers, missingGeometry} = extractPlanData(plan, section, 'WGS84', this.theme);
      this.activeGateName = markers.find(m => m.role === 'gate')?.label || '';
      this.syncGateVisibility();
      const features = [];
      for (const trace of traces) {
        for (const path of trace.paths) {
          features.push({
            type: 'Feature',
            properties: {color: trace.color, dashed: trace.dashed},
            geometry: {type: 'LineString', coordinates: path}
          });
        }
      }

      if (this.map && this.map.getSource('route-lines')) {
        this.map.getSource('route-lines').setData({type: 'FeatureCollection', features});
      }

      if (this.map && window.maplibregl) {
        for (const marker of markers) {
          const below = marker.role === 'gate' || marker.role.startsWith('off-');
          const m = new window.maplibregl.Marker({
            element: createApplePinEl(marker),
            anchor: below ? 'top' : 'bottom',
            offset: [0, below ? -7 : 7]
          }).setLngLat(marker.coord).addTo(this.map);
          this.routeMarkers.push(m);
        }
      }
      this._fitCoords = [
        ...markers.map(m => m.coord),
        ...traces.flatMap(t => t.paths.flat())
      ];
      return {missingGeometry};
    }

    fit() {
      if (!this.map || !window.maplibregl) return;
      const pts = this._fitCoords?.length ? this._fitCoords : (campus.boundary?.[0] || []);
      if (!pts.length) return;
      const bounds = new window.maplibregl.LngLatBounds();
      for (const p of pts) bounds.extend(p);
      this.map.fitBounds(bounds, {padding: this.getPadding(), maxZoom: 17.5, duration: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 0 : 380});
    }

    zoom(delta) {
      if (!this.map) return;
      const next = Math.max(9, Math.min(19.5, this.map.getZoom() + delta));
      this.map.easeTo({zoom: next, duration: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 0 : 220});
    }

    destroy() {
      clearTimeout(this.timer);
      for (const item of this.gateMarkers) item.marker.remove();
      for (const m of this.routeMarkers) m.remove();
      this.gateMarkers = [];
      this.routeMarkers = [];
      if (this.map) {
        try { this.map.remove(); } catch {}
        this.map = null;
      }
    }
  }

  /* -------------------- Engine 3: Offline 3x Retina Canvas Fallback -------------------- */

  class CanvasFallbackDriver {
    constructor(host, theme, getPadding, onBasemapReady) {
      this.host = host;
      this.theme = theme;
      this.getPadding = getPadding;
      this.traces = [];
      this.markers = [];
      this.section = 'campus';
      this.map = new MapCanvas(host, {center: [103.9825, 30.7662], zoom: 15.6, minZoom: 10, maxZoom: 19.5});
      this.map.addLayer({id: 'base', z: 1, draw: (ctx, map) => this.drawBase(ctx, map)});
      this.map.addLayer({id: 'route', z: 10, draw: (ctx, map) => this.drawJourney(ctx, map)});
      void cityBasemap.then(data => {
        if (!data || !this.host.isConnected) return;
        this.city = data;
        this.map.invalidate();
        onBasemapReady();
      });
    }

    setTheme(theme) {
      this.theme = theme;
      this.map.invalidate();
    }

    renderPlan(plan, section) {
      const {traces, markers, missingGeometry} = extractPlanData(plan, section, 'WGS84', this.theme);
      this.traces = traces;
      this.markers = markers;
      this.section = section;
      this.map.invalidate();
      return {missingGeometry};
    }

    fit() {
      const pts = [
        ...this.markers.map(m => m.coord),
        ...this.traces.flatMap(t => t.paths.flat())
      ];
      this.map.fitBounds(pts.length ? pts : campus.boundary[0], this.getPadding(), false);
    }

    zoom(delta) {
      const {center, zoom, minZoom, maxZoom} = this.map;
      this.map.setView(center.lng, center.lat, Math.max(minZoom, Math.min(maxZoom, zoom + delta)), true);
    }

    drawCityBasemap(ctx, map) {
      const center = project(map.center.lng, map.center.lat);
      const scale = map.scale();
      const screen = point => [
        (point.x - center.x) * scale + map.w / 2,
        (point.y - center.y) * scale + map.h / 2
      ];
      const dark = this.theme === 'dark';
      const drawLines = (lines, color, width) => {
        ctx.beginPath();
        for (const points of lines) {
          ctx.moveTo(...screen(points[0]));
          for (let i = 1; i < points.length; i++) ctx.lineTo(...screen(points[i]));
        }
        ctx.strokeStyle = color;
        ctx.lineWidth = width;
        ctx.stroke();
      };
      ctx.save();
      ctx.lineJoin = 'round';
      ctx.lineCap = 'round';
      drawLines(this.city.waterways, dark ? '#3d687d' : '#8ab8cf', 1.55);
      drawLines(this.city.roads, dark ? '#454d60' : '#c6c1b4', 1.05);
      drawLines(this.city.expressways, dark ? '#75624d' : '#ceac78', 1.5);
      const occupied = new Set();
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      for (const label of this.city.labels) {
        const [x, y] = screen(label);
        if (x < 30 || x > map.w - 30 || y < 12 || y > map.h - 12) continue;
        const slot = `${Math.floor(x / 75)}:${Math.floor(y / 34)}`;
        if (occupied.has(slot)) continue;
        occupied.add(slot);
        ctx.font = label.rank <= 5 ? 'bold 12px sans-serif' : '11px sans-serif';
        ctx.strokeStyle = dark ? '#11161f' : '#f4f3ee';
        ctx.lineWidth = 2.8;
        ctx.fillStyle = dark ? '#b6bec9' : '#5a605e';
        ctx.strokeText(label.name, x, y);
        ctx.fillText(label.name, x, y);
      }
      ctx.restore();
    }

    drawBase(ctx, map) {
      const P = APPLE_COLORS[this.theme] || APPLE_COLORS.light;
      ctx.fillStyle = P.canvasBg;
      ctx.fillRect(0, 0, map.w, map.h);

      ctx.strokeStyle = P.grid;
      ctx.lineWidth = 1;
      ctx.beginPath();
      for (let x = 44; x < map.w; x += 44) { ctx.moveTo(x + 0.5, 0); ctx.lineTo(x + 0.5, map.h); }
      for (let y = 44; y < map.h; y += 44) { ctx.moveTo(0, y + 0.5); ctx.lineTo(map.w, y + 0.5); }
      ctx.stroke();

      if (this.city && (this.section !== 'campus' || map.zoom < 14)) this.drawCityBasemap(ctx, map);

      if (pathPolyline(ctx, map, campus.boundary[0], true)) {
        ctx.fillStyle = P.campusFill;
        ctx.fill();
        ctx.strokeStyle = P.campusStroke;
        ctx.lineWidth = 1.4;
        ctx.setLineDash([6, 5]);
        ctx.stroke();
        ctx.setLineDash([]);
      }
      ctx.lineCap = 'round';
      ctx.lineJoin = 'round';
      for (const road of campus.roads || []) {
        if (!pathPolyline(ctx, map, road[0], false)) continue;
        ctx.strokeStyle = P.roadCasing;
        ctx.lineWidth = 4.4;
        ctx.stroke();
        ctx.strokeStyle = P.roadFill;
        ctx.lineWidth = 2.6;
        ctx.stroke();
      }
      for (const b of campus.buildings || []) {
        if (pathPolyline(ctx, map, b.r, true)) {
          ctx.fillStyle = P.buildingFill;
          ctx.fill();
          ctx.strokeStyle = P.buildingStroke;
          ctx.lineWidth = 0.9;
          ctx.stroke();
        }
      }
      if (map.zoom >= 13.8) {
        const activeGate = this.markers.find(m => m.role === 'gate')?.label || '';
        ctx.font = '600 11px -apple-system, BlinkMacSystemFont, "PingFang SC", sans-serif';
        ctx.textBaseline = 'middle';
        for (const gate of campus.gates || []) {
          if (gate.n === activeGate) continue;
          const p = map.toScreen(gate.x, gate.y);
          const w = ctx.measureText(gate.n).width + 20;
          const x = p.x - w / 2;
          const y = p.y - 12;
          roundRect(ctx, x, y, w, 20, 10);
          ctx.fillStyle = P.markerBg;
          ctx.fill();
          ctx.strokeStyle = P.buildingStroke;
          ctx.lineWidth = 0.8;
          ctx.stroke();
          ctx.fillStyle = '#ff9500';
          ctx.beginPath();
          ctx.arc(x + 8, y + 10, 3, 0, Math.PI * 2);
          ctx.fill();
          ctx.fillStyle = P.gateText;
          ctx.fillText(gate.n, x + 15, y + 10.5);
        }
      }
    }

    drawJourney(ctx, map) {
      const P = APPLE_COLORS[this.theme] || APPLE_COLORS.light;
      ctx.lineCap = 'round';
      ctx.lineJoin = 'round';
      for (const trace of this.traces) {
        for (const path of trace.paths) {
          if (!pathPolyline(ctx, map, path, false)) continue;
          ctx.strokeStyle = P.casing;
          ctx.lineWidth = 9;
          ctx.stroke();
          ctx.strokeStyle = trace.color;
          ctx.lineWidth = 5;
          ctx.setLineDash(trace.dashed ? [6, 5] : []);
          ctx.stroke();
          ctx.setLineDash([]);
        }
      }
      ctx.font = '600 12px -apple-system, BlinkMacSystemFont, "PingFang SC", sans-serif';
      ctx.textBaseline = 'middle';
      for (const m of this.markers) {
        const p = map.toScreen(...m.coord);
        const below = m.role === 'gate' || m.role.startsWith('off-');
        ctx.fillStyle = m.color;
        ctx.strokeStyle = '#fff';
        ctx.lineWidth = 2.5;
        ctx.beginPath();
        ctx.arc(p.x, p.y, 6.5, 0, Math.PI * 2);
        ctx.fill();
        ctx.stroke();
        const w = ctx.measureText(m.label).width + 22;
        const x = Math.max(8, Math.min(p.x - w / 2, map.w - w - 8));
        const y = below ? p.y + 11 : p.y - 35;
        roundRect(ctx, x, y, w, 24, 12);
        ctx.fillStyle = P.markerBg;
        ctx.fill();
        ctx.strokeStyle = P.buildingStroke;
        ctx.lineWidth = 0.8;
        ctx.stroke();
        ctx.fillStyle = m.color;
        ctx.beginPath();
        ctx.arc(x + 9, y + 12, 3.2, 0, Math.PI * 2);
        ctx.fill();
        ctx.fillStyle = P.gateText;
        ctx.fillText(m.label, x + 16, y + 12.5);
      }
    }

    destroy() {
      this.map.destroy();
    }
  }

  /* -------------------- Unified Dual-Engine Facade: RouteMap -------------------- */

  class RouteMap {
    constructor(container, statusNode) {
      this.container = container;
      this.statusNode = statusNode;
      this.theme = document.documentElement.dataset.theme === 'dark' ? 'dark' : 'light';
      this.plan = null;
      this.section = 'campus';
      this.missingGeometry = 0;
      this.driver = null;
      this.mode = readMapMode();
      this.engineInfo = {active: 'canvas', mode: this.mode};
      this.listeners = [];
      this.bootSeq = 0;

      // Replace the old preference with a mode-only value on the next settings change.
      try { sessionStorage.setItem(OVERRIDE_KEY, JSON.stringify({mode: this.mode})); } catch {}
      this.mountCanvas();
      void this.configureMap(this.mode);
      window.addEventListener('offline', () => {
        this.bootSeq += 1;
        this.mountCanvas();
      });
      window.addEventListener('online', () => void this.configureMap(this.mode, {persist: false}));
    }

    onEngineChange(fn) {
      this.listeners.push(fn);
      fn(this.engineInfo);
    }

    emitEngineInfo(active) {
      this.engineInfo = {active, mode: this.mode};
      this.updateStatus();
      for (const fn of this.listeners) fn(this.engineInfo);
    }

    fitPadding() {
      if (window.innerWidth <= 860) return {top: 72, right: 24, bottom: 72, left: 24};
      const shell = document.querySelector('.map-shell');
      const collapsed = document.body.classList.contains('drawer-collapsed');
      const leftWidth = shell && !collapsed ? shell.getBoundingClientRect().right + 84 : 112;
      return {top: 88, right: 84, bottom: 76, left: Math.min(leftWidth, window.innerWidth * 0.56)};
    }

    makeLayerHost() {
      const host = document.createElement('div');
      host.className = 'map-engine-host';
      host.style.visibility = 'hidden';
      this.container.appendChild(host);
      return host;
    }

    discard(driver) {
      try { driver.destroy(); } finally { driver.host.remove(); }
    }

    activate(driver, engine) {
      const previous = this.driver;
      driver.setTheme(this.theme);
      this.missingGeometry = driver.renderPlan(this.plan, this.section).missingGeometry;
      driver.fit();
      this.driver = driver;
      driver.host.style.visibility = '';
      if (previous) this.discard(previous);
      this.emitEngineInfo(engine);
    }

    mountCanvas() {
      if (this.driver instanceof CanvasFallbackDriver) {
        this.emitEngineInfo('canvas');
        return;
      }
      const driver = new CanvasFallbackDriver(this.makeLayerHost(), this.theme, () => this.fitPadding(), () => {
        if (this.driver === driver) this.updateStatus();
      });
      this.activate(driver, 'canvas');
    }

    async fetchServerConfig() {
      try {
        const res = await fetch('/api/map/config', {cache: 'no-store', signal: AbortSignal.timeout(3000)});
        if (res.ok) return await res.json();
      } catch {
        // Offline / static preview without backend config endpoint
      }
      return null;
    }

    async authorizeAmap(serviceHost) {
      try {
        // SDK 的 complete 也会在授权失败后触发。先检查同一代理初始化接口。
        const response = await fetch(`${serviceHost}/v3/log/init`, {
          cache: 'no-store', signal: AbortSignal.timeout(2500)
        });
        if (!response.ok) return false;
        const result = await response.json();
        return String(result.status) === '1' || String(result.infocode) === '10000';
      } catch {
        return false;
      }
    }

    async configureMap(mode, {persist = true} = {}) {
      this.mode = mode;
      if (persist) {
        try { sessionStorage.setItem(OVERRIDE_KEY, JSON.stringify({mode})); } catch {}
      }
      const seq = ++this.bootSeq;
      if (mode === 'offline' || navigator.onLine === false) {
        this.mountCanvas();
        return this.engineInfo;
      }
      if (mode === 'default') {
        const config = await this.fetchServerConfig();
        if (seq !== this.bootSeq) return null;
        if (config?.provider === 'AMAP' && config.amapJsKey && config.serviceHost) {
          const serviceHost = `${location.origin}${config.serviceHost}`;
          const authorized = await this.authorizeAmap(serviceHost);
          if (seq !== this.bootSeq) return null;
          if (authorized) {
            const amap = new AMapDriver(this.makeLayerHost(), this.theme, () => this.fitPadding());
            const available = await this.tryDriver(seq, amap, 'amap', () => amap.init(config.amapJsKey, {serviceHost}));
            if (seq !== this.bootSeq) return null;
            if (available) return this.engineInfo;
          }
        }
      }
      const libre = new MapLibreDriver(this.makeLayerHost(), this.theme, () => this.fitPadding(), () => {
        if (this.driver === libre) this.mountCanvas();
      });
      const available = await this.tryDriver(seq, libre, 'maplibre', () => libre.init());
      if (seq !== this.bootSeq) return null;
      if (!available) this.mountCanvas();
      return this.engineInfo;
    }

    async tryDriver(seq, driver, engine, init) {
      try {
        await init();
        if (seq === this.bootSeq) {
          this.activate(driver, engine);
          return true;
        }
      } catch {}
      this.discard(driver);
      return false;
    }

    setTheme(theme) {
      const next = theme === 'dark' ? 'dark' : 'light';
      if (this.theme === next) return;
      this.theme = next;
      if (this.driver) {
        this.driver.setTheme(next);
        if (this.plan) this.driver.renderPlan(this.plan, this.section);
      }
    }

    refreshColors() {
      if (this.driver && this.plan) this.driver.renderPlan(this.plan, this.section);
    }

    setPlan(plan, section = 'campus') {
      this.plan = plan || null;
      this.section = section;
      if (this.driver) {
        const res = this.driver.renderPlan(this.plan, this.section);
        this.missingGeometry = res.missingGeometry;
        this.driver.fit();
      }
      this.updateStatus();
    }

    fit() {
      if (this.driver) this.driver.fit();
    }

    zoom(delta) {
      if (this.driver) this.driver.zoom(delta);
    }

    updateStatus() {
      const attrib = document.getElementById('map-attribution');
      if (attrib) {
        if (this.engineInfo.active === 'amap') {
          attrib.textContent = '© 高德地图 · WebGL 矢量';
          attrib.href = 'https://lbs.amap.com/';
        } else if (this.engineInfo.active === 'maplibre') {
          attrib.textContent = 'OpenFreeMap © OpenMapTiles · OpenStreetMap';
          attrib.href = 'https://www.openstreetmap.org/copyright';
        } else {
          attrib.textContent = this.driver?.city && this.section !== 'campus'
            ? '成都及犀浦校区离线底图 · OpenFreeMap / © OpenMapTiles / © OpenStreetMap'
            : '犀浦校区离线底图 © OpenStreetMap';
          attrib.href = 'https://www.openstreetmap.org/copyright';
        }
      }
      if (!this.statusNode) return;
      if (this.missingGeometry > 0) {
        this.statusNode.textContent = `${this.missingGeometry} 个分段无轨迹，详见行程分段`;
      } else if (!this.plan) {
        this.statusNode.textContent = this.engineInfo.active === 'amap'
          ? '高德高清矢量底图'
          : this.engineInfo.active === 'maplibre'
            ? '开源高清矢量底图（免 Key）'
            : '犀浦校区离线矢量底图';
      } else {
        this.statusNode.textContent = '';
      }
    }
  }

  window.RouteMap = RouteMap;
})();
