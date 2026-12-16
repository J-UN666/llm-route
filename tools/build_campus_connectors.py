#!/usr/bin/env python3
"""构建 W1-05 校园入口到实际出校点的固定步行接驳应用数据。

输入（只读来源，不修改）：
  source-data/校园数据/cleaned/graph_nodes_candidates.json
  source-data/校园数据/cleaned/graph_edges_candidates.json

输出：
  backend/src/main/resources/data/campus-connectors.json

方法：
  1. 在 OSM WGS84 路网上做 Dijkstra 最短路；排除 walk_permission=prohibited 与
     crosses_campus_boundary 的边（校园接驳止于校门出校点，不进入城市道路）。
  2. 为各起点的楼外接入点计算到应用地图中所有校门的步行路径。
  3. 连续且同一 OSM way 的边合并为一个 segment，按顺序保存说明、米数、估算秒数、
     通行状态与 WGS84 几何；总米数/总秒数由 segment 加总，供验收核对。
  4. 估算速度 1.33 m/s（约 4.8 km/h），每段秒数向上取整，总秒数=各段之和。
  5. 记录东门团队确认和其余校门的路网来源。

脚本只使用 Python 标准库，可重复执行得到完全相同的 JSON（无时间戳、无随机量）。
"""

from __future__ import annotations

import heapq
import json
import math
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
CLEANED_DIR = REPO_ROOT / "source-data" / "校园数据" / "cleaned"
NODES_PATH = CLEANED_DIR / "graph_nodes_candidates.json"
EDGES_PATH = CLEANED_DIR / "graph_edges_candidates.json"
OUTPUT_PATH = REPO_ROOT / "backend" / "src" / "main" / "resources" / "data" / "campus-connectors.json"

DATA_VERSION = "2026-12-14.1"
TRIAL_SOURCE_REF = "PROJECT_ALL_GATES_TRIAL_2026_11_20"
GATE_ROUTING_BASIS = "步行出校纳入路线规划。"
CAMPUS_WEB_PATH = REPO_ROOT / "web" / "data" / "campus.json"
REVIEWED_AT = "2026-11-15"
TEAM_SOURCE_REF = "TEAM_CONFIRMATION_2026_11_15"
DEMO_RULE_REF = "DEMO_WALKWAY_DEFAULT_OPEN"
GATE_HOURS_RULE_REF = "PROJECT_GATE_HOURS_UNRESTRICTED_2026_11_19"
AMAP_WALK_REF = "AMAP_WALKING_2026_11_19"
WALKING_SPEED_MPS = 1.33
DURATION_BASIS = f"每段按 {WALKING_SPEED_MPS} m/s 估算，秒数向上取整，总耗时为各段之和。"
EARTH_RADIUS_M = 6371008.8

LIBRARY_ORIGIN_ID = "osm_way_1098786977"
LIBRARY_ORIGIN_NAME = "西南交通大学犀浦校区图书馆"
LIBRARY_ACCESS_NODE = "osm_node_5167087319"

DORM1_ORIGIN_ID = "osm_way_1099340057"
DORM1_ORIGIN_NAME = "天佑斋1号楼"
DORM1_ACCESS_NODE = "osm_node_9893299669"

EAST_GATE_ID = "campus_gate_east"
EAST_GATE_NAME = "东门"
EAST_GATE_INBOUND_NODE = "osm_node_4150911420"
EAST_GATE_OUTBOUND_NODE = "osm_node_13469658219"
LOCKED_SOUTHWEST_GATE = "osm_node_9893305424"

WEST_TURNSTILE_ID = "campus_gate_west_turnstile"
WEST_TURNSTILE_EXIT_NODE = "osm_node_10058069707"
WEST_TURNSTILE_ROAD_NODE = "campus_node_jinghua_west_turnstile"
WEST_TURNSTILE_ROAD_EDGE = "osm_edge_413859296_16"
WEST_TURNSTILE_SOURCE_REF = "USER_WEST_TURNSTILE_2026_12_01"

GATE_KEYS = {
    EAST_GATE_ID: "east",
    "osm_node_2178309445": "south",
    "osm_node_2178323767": "northwest",
    "osm_node_8386702126": "wind_tunnel",
    "campus_gate_west": "west",
    WEST_TURNSTILE_ID: "west_turnstile",
}

LIBRARY_SEGMENT_DESCRIPTIONS = [
    "从图书馆东北侧楼外步道接入点出发，沿步行区向东北至图书馆北侧主轴线",
    "沿图书馆北侧主轴线步行区向东偏南至东侧通道",
    "沿图书馆东侧自行车/步行通道向东北至校园内部道路",
    "沿校园内部道路向东北至知行路",
    "沿知行路向东南至东门内路口",
    "沿东门出校单向车道向东北步行至东门出校点",
]

DORM1_SEGMENT_DESCRIPTIONS = [
    "从天佑斋1号楼北侧楼外接入点沿人行步道向西南",
    "沿天佑斋1号、2号楼东侧人行步道向北",
    "沿人行步道向东南接入宿舍区内部道路",
    "沿宿舍区生活性道路向东北",
    "沿宿舍区东侧自行车/步行通道向东北",
    "过玻璃桥/蓝桥（自行车/步行通道）向东北",
    "沿湖东侧自行车/步行通道向东北",
    "沿宿舍区生活性道路向西北",
    "沿自行车/步行通道向东北",
    "沿自行车/步行通道向西北",
    "沿生活性道路向东北",
    "沿人行步道向北",
    "沿生活性道路向东北",
    "沿生活性道路向东北",
    "过生活性道路交叉口",
    "沿北区生活性道路向东北",
    "沿知行路向西北至东门内路口",
    "沿东门出校单向车道向东北步行至东门出校点",
]

HIGHWAY_NAMES = {
    "footway": "人行步道",
    "pedestrian": "步行区步道",
    "cycleway": "自行车/步行通道",
    "living_street": "生活性道路",
    "residential": "校园道路",
    "path": "小径",
    "steps": "台阶",
}


def load_json(path: Path):
    with path.open("r", encoding="utf-8") as handle:
        return json.load(handle)


def haversine_m(lon1: float, lat1: float, lon2: float, lat2: float) -> float:
    phi1, phi2 = math.radians(lat1), math.radians(lat2)
    dphi = math.radians(lat2 - lat1)
    dlambda = math.radians(lon2 - lon1)
    a = math.sin(dphi / 2) ** 2 + math.cos(phi1) * math.cos(phi2) * math.sin(dlambda / 2) ** 2
    return 2 * EARTH_RADIUS_M * math.asin(math.sqrt(a))


def add_west_turnstile_link(nodes, edges):
    """在应用路网上把旋转门沿垂线接到菁华路，来源路网保持原样。"""
    coordinates = {node["node_id"]: (node["longitude"], node["latitude"]) for node in nodes}
    road_index, road = next((index, edge) for index, edge in enumerate(edges)
                            if edge["edge_id"] == WEST_TURNSTILE_ROAD_EDGE)
    start_id, end_id = road["from_node_id"], road["to_node_id"]
    start_lon, start_lat = coordinates[start_id]
    end_lon, end_lat = coordinates[end_id]
    gate_lon, gate_lat = coordinates[WEST_TURNSTILE_EXIT_NODE]
    # 局部等距近似下，先把经度差换算到与纬度差相同的尺度，再求垂足。
    scale = math.cos(math.radians(gate_lat))
    dx, dy = (end_lon - start_lon) * scale, end_lat - start_lat
    offset = ((gate_lon - start_lon) * scale * dx + (gate_lat - start_lat) * dy) / (dx * dx + dy * dy)
    if not 0 < offset < 1:
        raise ValueError("西门旋转门的垂足不在指定菁华路路段内")
    junction = (round(start_lon + offset * (end_lon - start_lon), 7), round(start_lat + offset * dy, 7))
    nodes.append({"node_id": WEST_TURNSTILE_ROAD_NODE, "longitude": junction[0], "latitude": junction[1]})
    edges[road_index:road_index + 1] = [
        {**road, "edge_id": f"{WEST_TURNSTILE_ROAD_EDGE}_a", "to_node_id": WEST_TURNSTILE_ROAD_NODE,
         "length_m": haversine_m(*coordinates[start_id], *junction)},
        {**road, "edge_id": f"{WEST_TURNSTILE_ROAD_EDGE}_b", "from_node_id": WEST_TURNSTILE_ROAD_NODE,
         "length_m": haversine_m(*junction, *coordinates[end_id])},
    ]
    link = {
        "edge_id": "campus_edge_west_turnstile_link",
        "from_node_id": WEST_TURNSTILE_ROAD_NODE,
        "to_node_id": WEST_TURNSTILE_EXIT_NODE,
        "osm_way_id": None,
        "name": "西门旋转门接驳步道",
        "highway": "footway",
        "length_m": haversine_m(*junction, gate_lon, gate_lat),
        "walk_permission": "unspecified",
        "access": None,
        "bridge": None,
        "crosses_campus_boundary": False,
        "source_id": WEST_TURNSTILE_SOURCE_REF,
    }
    edges.append(link)
    return link


def build_graph(nodes, edges):
    adjacency = {}
    for edge in edges:
        if edge["walk_permission"] == "prohibited":
            continue  # 禁行路段不进入任何接驳路线
        if edge["crosses_campus_boundary"]:
            continue  # 校园接驳止于校门出校点
        start = edge["from_node_id"]
        end = edge["to_node_id"]
        if start not in nodes or end not in nodes:
            continue
        adjacency.setdefault(start, []).append((end, edge))
        adjacency.setdefault(end, []).append((start, edge))
    return adjacency


def shortest_path(adjacency, nodes, source, target):
    distances = {source: 0.0}
    previous = {}
    queue = [(0.0, source)]
    visited = set()
    while queue:
        distance, node_id = heapq.heappop(queue)
        if node_id in visited:
            continue
        visited.add(node_id)
        if node_id == target:
            break
        for neighbour, edge in adjacency.get(node_id, []):
            candidate = distance + edge["length_m"]
            if candidate < distances.get(neighbour, math.inf):
                distances[neighbour] = candidate
                previous[neighbour] = (node_id, edge)
                heapq.heappush(queue, (candidate, neighbour))
    if target not in distances:
        raise RuntimeError(f"路网不可达：{source} -> {target}")
    edges_on_path = []
    current = target
    while current != source:
        parent, edge = previous[current]
        edges_on_path.append((parent, current, edge))
        current = parent
    edges_on_path.reverse()
    return distances[target], edges_on_path


def group_segments(edges_on_path):
    groups = []
    for start, end, edge in edges_on_path:
        key = (edge["osm_way_id"], edge["highway"], edge["walk_permission"], edge["access"], edge["name"])
        if groups and groups[-1]["key"] == key:
            group = groups[-1]
            group["edge_ids"].append(edge["edge_id"])
            group["osm_way_ids"].add(edge["osm_way_id"])
            group["node_ids"].append(end)
            group["length_m"] += edge["length_m"]
        else:
            groups.append({
                "key": key,
                "edge_ids": [edge["edge_id"]],
                "osm_way_ids": {edge["osm_way_id"]},
                "source_id": edge["source_id"],
                "node_ids": [start, end],
                "length_m": edge["length_m"],
                "highway": edge["highway"],
                "walk_permission": edge["walk_permission"],
                "access": edge["access"],
                "name": edge["name"],
            })
    return groups


def passability(group, is_gate_lane: bool):
    if group["walk_permission"] == "prohibited":
        return "PROHIBITED", "禁止步行。"
    basis = "东门出校方向" if is_gate_lane else "校内步行段"
    return (
        "OPEN",
        f"{basis}（团队确认）；OSM：highway={group['highway']}、"
        f"walk_permission={group['walk_permission']}、access={group['access']}。距离与耗时为地图估算。",
    )


def make_geometry(nodes, node_ids):
    points = [nodes[node_id] for node_id in node_ids]
    return {
        "coordinateSystem": "WGS84",
        "points": [[round(node["longitude"], 7), round(node["latitude"], 7)] for node in points],
    }


def make_segments(nodes, groups, descriptions, gate_lane_last: bool, *, trial=False):
    segments = []
    duration_sum = 0
    for index, group in enumerate(groups):
        order = index + 1
        description = descriptions[index] if index < len(descriptions) else (
            f"沿{HIGHWAY_NAMES.get(group['highway'], group['highway'])}步行"
        )
        is_gate_lane = gate_lane_last and index == len(groups) - 1
        status, note = passability(group, is_gate_lane)
        if trial and status != "PROHIBITED":
            status = "ASSUMED_OPEN"
            note = f"OSM：walk_permission={group['walk_permission']}，access={group['access']}。"
        refs = ["S04", TRIAL_SOURCE_REF] if trial else ["S04", TEAM_SOURCE_REF, DEMO_RULE_REF]
        if group["source_id"] == WEST_TURNSTILE_SOURCE_REF:
            description = "从菁华路垂直接入西门旋转门"
            note = "用户确认可从菁华路步行出校；接驳线按垂足估算。"
            refs = [WEST_TURNSTILE_SOURCE_REF]
        seconds = math.ceil(round(group["length_m"], 2) / WALKING_SPEED_MPS)
        duration_sum += seconds
        geometry = make_geometry(nodes, group["node_ids"])
        # 几何折线长度必须与分段米数一致（同源 WGS84 Haversine）。
        geometry_length = sum(
            haversine_m(*geometry["points"][i], *geometry["points"][i + 1])
            for i in range(len(geometry["points"]) - 1)
        )
        if abs(geometry_length - group["length_m"]) > 0.05:
            raise RuntimeError(
                f"分段 {order} 几何长度 {geometry_length:.3f} 与 edge length {group['length_m']:.3f} 不一致"
            )
        segments.append({
            "segmentId": None,  # 由调用方按连接 ID 填充
            "order": order,
            "description": description,
            "fromPointId": group["node_ids"][0],
            "toPointId": group["node_ids"][-1],
            "lengthMeters": round(group["length_m"], 2),
            "durationSeconds": seconds,
            "highway": group["highway"],
            "roadName": group["name"],
            "passabilityStatus": status,
            "passabilityNote": note,
            "geometry": geometry,
            "osmWayIds": sorted(str(way) for way in group["osm_way_ids"] if way is not None),
            "sourceRefs": refs,
        })
    return segments, duration_sum


def make_point(nodes, node_id, position_role, evidence=None):
    node = nodes[node_id]
    point = {
        "pointId": node_id,
        "longitude": node["longitude"],
        "latitude": node["latitude"],
        "coordinateSystem": "WGS84",
        "positionRole": position_role,
    }
    if evidence is not None:
        point["evidence"] = evidence
    return point


def approved_demo_connector(nodes, edges_on_path, connector_id, origin_id, origin_name, origin_node,
                            segment_descriptions, verification_basis):
    groups = group_segments(edges_on_path)
    if len(groups) != len(segment_descriptions):
        raise RuntimeError(
            f"{connector_id} 分段数 {len(groups)} 与说明数 {len(segment_descriptions)} 不一致"
        )
    segments, duration_sum = make_segments(nodes, groups, segment_descriptions, gate_lane_last=True)
    for segment in segments:
        segment["segmentId"] = f"{connector_id}_{segment['order']:02d}"
    # 总量必须等于写入 JSON 的分段米数之和（分段各自保留 2 位小数），而不是未取整的原始长度，
    # 这样“总米数由分段加总”在文件层面严格成立、可被外部逐段核对。
    walk_meters = round(sum(segment["lengthMeters"] for segment in segments), 2)
    if abs(walk_meters - sum(segment["lengthMeters"] for segment in segments)) > 1e-9:
        raise RuntimeError(f"{connector_id} 总米数与分段和不一致")
    if segments[0]["fromPointId"] != origin_node:
        raise RuntimeError(f"{connector_id} 首段起点与入口接入点不一致")
    if segments[-1]["toPointId"] != EAST_GATE_OUTBOUND_NODE:
        raise RuntimeError(f"{connector_id} 末段终点与东门出校点不一致")
    connector = {
        "id": connector_id,
        "originId": origin_id,
        "originName": origin_name,
        "originPoint": make_point(nodes, origin_node, "building_external_access_point", [
            "演示采用现有楼外路网接入点；用户同意不要求精确到楼门。坐标取自 S04 OSM WGS84 路网节点。",
            "S01/S02 官方总平面图用于建筑与周边路径的定性对照；通行依据为团队确认。",
        ]),
        "gateId": EAST_GATE_ID,
        "gateName": EAST_GATE_NAME,
        "gatePoints": [
            {
                "pointId": EAST_GATE_INBOUND_NODE,
                "longitude": nodes[EAST_GATE_INBOUND_NODE]["longitude"],
                "latitude": nodes[EAST_GATE_INBOUND_NODE]["latitude"],
                "coordinateSystem": "WGS84",
                "direction": "INBOUND",
                "positionRole": "gate_inbound_lane",
                "evidence": [
                    "S04 OSM way 532472151：进校方向单向车道（oneway=yes、access=permit），"
                    "节点顺序为校外→osm_node_4150911420→校内",
                    "W1-04 campus_gate_east 合并的进校侧节点",
                ],
            },
            {
                "pointId": EAST_GATE_OUTBOUND_NODE,
                "longitude": nodes[EAST_GATE_OUTBOUND_NODE]["longitude"],
                "latitude": nodes[EAST_GATE_OUTBOUND_NODE]["latitude"],
                "coordinateSystem": "WGS84",
                "direction": "OUTBOUND",
                "positionRole": "gate_exit",
                "evidence": [
                    "S04 OSM way 532472150：出校方向单向车道（oneway=yes、access=permit），"
                    "节点顺序为校内→osm_node_12113987436→osm_node_13469658219→校外",
                    "W1-04 application-places.json campus_gate_east routingPosition 指向该节点",
                ],
            },
        ],
        "gateExitPoint": make_point(nodes, EAST_GATE_OUTBOUND_NODE, "gate_exit", [
            "S04 OSM 东门出校方向门节点（barrier=gate），位于校园边界外侧出校车道上",
            "W1-04 应用地点已把 campus_gate_east 的 routingPosition 定为该点",
            "2026-11-15 团队确认东门出校方向可步行。",
        ]),
        "segments": segments,
        "walkMeters": walk_meters,
        "durationSeconds": duration_sum,
        "durationBasis": DURATION_BASIS,
        "verificationStatus": "APPLICATION_VERIFIED",
        "verifiedAt": REVIEWED_AT,
        "verificationMethod": "团队确认楼外接入点和东门步行通行，距离和耗时按地图路网估算。",
        "verificationBasis": verification_basis + [
            "TEAM_CONFIRMATION_2026_11_15：东门出校方向可步行。",
            "DEMO_WALKWAY_DEFAULT_OPEN：校园段从楼外人行路网接入。",
            f"{GATE_HOURS_RULE_REF}：东门接驳的算路时段不限。",
        ],
        "missingEvidence": [],
        "accessRules": {
            "direction": "OUTBOUND",
            "pedestrianAccess": "PERMITTED",
            "pedestrianAccessBasis": "2026-11-15 团队确认东门出校方向可步行。",
            "gateOpenHours": "算路时段不限",
            "gateOpenHoursStatus": "PROJECT_ASSUMED_UNRESTRICTED",
            "timeRestrictions": [],
            "timeRestrictionBasis": f"{GATE_HOURS_RULE_REF}：算路时段不限。",
        },
        "sourceRefs": ["S01", "S02", "S04", TEAM_SOURCE_REF, DEMO_RULE_REF, GATE_HOURS_RULE_REF, AMAP_WALK_REF],
        "unavailableReasonCode": None,
        "unavailableReason": None,
    }
    return connector


TRIAL_ORIGINS = {
    "osm_way_207570532": ("gym", "体育馆"),
    "swjtu_org_99": ("admin", "综合楼"),
    "osm_way_413859292": ("canteen4", "四食堂(馨园)"),
    "osm_way_413859294": ("civil", "土木工程实验教学中心"),
}


def trial_connector(nodes, path, origin, gate):
    origin_key, origin_id, origin_name, origin_node = origin
    gate_id, gate_name = gate["id"], gate["n"]
    exit_id = gate.get("routeNodeId", gate_id)
    connector_id = f"connector_{origin_key}_{GATE_KEYS[gate_id]}_gate"
    segments, seconds = make_segments(nodes, group_segments(path), [], gate_lane_last=False, trial=True)
    for segment in segments:
        segment["segmentId"] = f"{connector_id}_{segment['order']:02d}"
    exit_point = make_point(nodes, exit_id, "gate_exit")
    refs = ["S04", "web/data/campus.json", TRIAL_SOURCE_REF]
    basis = [f"出校点采用 OSM 路网节点 {exit_id}。"]
    if gate_id == "campus_gate_west":
        basis.append("2026-11-20 高德步行规划至交大兴业北街站 D2 口，项目出校路网点出发约 377 米，西门展示点出发约 316 米。")
        refs.extend(["https://www.amap.com/place/BX10030840", "https://lbs.amap.com/api/webservice/guide/api/direction/"])
    if origin_id in TRIAL_ORIGINS:
        refs.append("AMAP_WALKING_2026_12_14")
        basis.append("起点为高德步行轨迹与 OSM 路网交叉核对的楼外道路，详见 application-places.json。")
    turnstile = gate_id == WEST_TURNSTILE_ID
    if turnstile:
        basis.append("用户确认可步行出校；按菁华路垂足建立校内接驳。")
        refs.append(WEST_TURNSTILE_SOURCE_REF)
    return {
        "id": connector_id,
        "originId": origin_id,
        "originName": origin_name,
        "originPoint": make_point(nodes, origin_node, "building_external_access_point"),
        "gateId": gate_id,
        "gateName": gate_name,
        "gatePoints": [{**exit_point, "direction": "OUTBOUND"}],
        "gateExitPoint": exit_point,
        "segments": segments,
        "walkMeters": round(sum(segment["lengthMeters"] for segment in segments), 2),
        "durationSeconds": seconds,
        "durationBasis": DURATION_BASIS,
        "verificationStatus": "PROJECT_ASSUMED_OPEN",
        "verificationMethod": "OSM 步行路网和菁华路垂直接驳估算" if turnstile else "OSM 步行路网估算",
        "verificationBasis": basis,
        "missingEvidence": ([] if turnstile else ["实际人行通行与开放时段"])
                           + (["楼外接入点现场通行"] if origin_id in TRIAL_ORIGINS else []),
        "accessRules": {
            "direction": "OUTBOUND",
            "pedestrianAccess": "PERMITTED" if turnstile else "ASSUMED_OPEN",
            "pedestrianAccessBasis": "用户确认此处可步行出校。" if turnstile else GATE_ROUTING_BASIS,
            "gateOpenHours": "24小时开放" if turnstile else "算路时段不限",
            "gateOpenHoursStatus": "APPLICATION_VERIFIED" if turnstile else "PROJECT_ASSUMED_UNRESTRICTED",
            "timeRestrictions": [],
            "timeRestrictionBasis": "用户确认24小时开放。" if turnstile else "算路时段不限。",
        },
        "sourceRefs": refs,
        "unavailableReasonCode": None,
        "unavailableReason": None,
    }


def validate_connectors(connectors, gates, origins):
    ids = [connector["id"] for connector in connectors]
    if len(ids) != len(set(ids)):
        raise RuntimeError("接驳 ID 重复")
    approved = [connector for connector in connectors
                if connector["verificationStatus"] == "APPLICATION_VERIFIED"]
    if len(approved) < 2 or len({connector["originId"] for connector in approved}) < 2:
        raise RuntimeError("验收要求至少两个起点各有一条团队确认可用的演示接驳")
    for connector in approved:
        if TEAM_SOURCE_REF not in connector["sourceRefs"] or DEMO_RULE_REF not in connector["sourceRefs"]:
            raise RuntimeError(f"{connector['id']} 缺少团队确认与演示规则来源")
        if connector["missingEvidence"]:
            raise RuntimeError(
                f"{connector['id']} 仍列有 {len(connector['missingEvidence'])} 项缺失证据，"
                "不能标记 APPLICATION_VERIFIED"
            )
    pairs = {(connector["originId"], connector["gateId"]) for connector in connectors}
    expected = {(origin[1], gate["id"]) for origin in origins for gate in gates}
    if pairs != expected or len(connectors) != len(expected):
        raise RuntimeError("每个起点必须恰有一条到各校门的接驳")
    exits = {gate["id"]: gate.get("routeNodeId", gate["id"]) for gate in gates}
    for connector in connectors:
        if not connector["segments"]:
            raise RuntimeError(f"{connector['id']} 缺少步行分段")
        if connector["gateExitPoint"] is None:
            raise RuntimeError(f"{connector['id']} 缺少 gateExitPoint")
        outbound = [
            point for point in connector["gatePoints"]
            if point["direction"] == "OUTBOUND"
        ]
        if len(outbound) != 1 or outbound[0]["pointId"] != connector["gateExitPoint"]["pointId"]:
            raise RuntimeError(f"{connector['id']} 的 gateExitPoint 不属于该物理出校点")
        if connector["gateExitPoint"]["pointId"] != exits[connector["gateId"]]:
            raise RuntimeError(f"{connector['id']} 校门 ID 与出校物理点不匹配")
        segment_sum = sum(segment["lengthMeters"] for segment in connector["segments"])
        if round(segment_sum, 2) != connector["walkMeters"]:
            raise RuntimeError(f"{connector['id']} 总米数与分段和不一致")
        duration_sum = sum(segment["durationSeconds"] for segment in connector["segments"])
        if duration_sum != connector["durationSeconds"]:
            raise RuntimeError(f"{connector['id']} 总秒数与分段和不一致")
        expected_durations = [
            math.ceil(segment["lengthMeters"] / WALKING_SPEED_MPS) for segment in connector["segments"]
        ]
        if expected_durations != [segment["durationSeconds"] for segment in connector["segments"]]:
            raise RuntimeError(f"{connector['id']} 分段秒数与 1.33 m/s 口径不一致")
        first = connector["segments"][0]
        last = connector["segments"][-1]
        if first["geometry"]["points"][0] != [connector["originPoint"]["longitude"], connector["originPoint"]["latitude"]]:
            raise RuntimeError(f"{connector['id']} 几何起点与 originPoint 不一致")
        if last["geometry"]["points"][-1] != [
            connector["gateExitPoint"]["longitude"], connector["gateExitPoint"]["latitude"]
        ]:
            raise RuntimeError(f"{connector['id']} 几何终点与 gateExitPoint 不一致")
        if first["fromPointId"] != connector["originPoint"]["pointId"]:
            raise RuntimeError(f"{connector['id']} 首段起点与 originPoint.pointId 不一致")
        if last["toPointId"] != connector["gateExitPoint"]["pointId"]:
            raise RuntimeError(f"{connector['id']} 末段终点与 gateExitPoint.pointId 不一致")
        for segment in connector["segments"]:
            if segment["passabilityStatus"] == "PROHIBITED":
                raise RuntimeError(f"{connector['id']} 含禁行分段 {segment['segmentId']}")
            if segment["geometry"]["coordinateSystem"] != "WGS84":
                raise RuntimeError(f"{connector['id']} 分段坐标系不是 WGS84")


def main():
    nodes_list = [node for node in load_json(NODES_PATH) if node["node_id"] != LOCKED_SOUTHWEST_GATE]
    edges = load_json(EDGES_PATH)
    turnstile_link = add_west_turnstile_link(nodes_list, edges)
    nodes = {node["node_id"]: node for node in nodes_list}
    # 旋转门短接驳只追加到对应出校路线，避免其他路线借道校门。
    adjacency = build_graph(nodes, (edge for edge in edges if edge is not turnstile_link))

    _, library_path = shortest_path(adjacency, nodes, LIBRARY_ACCESS_NODE, EAST_GATE_OUTBOUND_NODE)
    _, dorm1_path = shortest_path(adjacency, nodes, DORM1_ACCESS_NODE, EAST_GATE_OUTBOUND_NODE)

    library_connector = approved_demo_connector(
        nodes, library_path, "connector_library_east_gate",
        LIBRARY_ORIGIN_ID, LIBRARY_ORIGIN_NAME, LIBRARY_ACCESS_NODE,
        LIBRARY_SEGMENT_DESCRIPTIONS,
        verification_basis=[
            "S04 OSM WGS84：图书馆楼外接入点 osm_node_5167087319，经步行区、校园道路与知行路连接东门。",
            "S01/S02 总平面图用于对照建筑与楼外路径。",
            "东门出校点与 W1-04 campus_gate_east 对齐：osm_node_13469658219。",
            f"{AMAP_WALK_REF}：对转换后的楼外接入点和东门出校点复查，返回 894 米、715 秒，终点接近传入出校点。",
        ],
    )
    dorm1_connector = approved_demo_connector(
        nodes, dorm1_path, "connector_dorm1_east_gate",
        DORM1_ORIGIN_ID, DORM1_ORIGIN_NAME, DORM1_ACCESS_NODE,
        DORM1_SEGMENT_DESCRIPTIONS,
        verification_basis=[
            "S04 OSM WGS84：天佑斋1号楼外接入点 osm_node_9893299669，经宿舍区通道与知行路连接东门。",
            "S01/S02 总平面图用于对照建筑与楼外路径。",
            "东门出校点与 W1-04 campus_gate_east 对齐：osm_node_13469658219。",
            f"{AMAP_WALK_REF}：对转换后的楼外接入点和东门出校点复查，返回 1830 米、1464 秒，终点接近传入出校点。",
        ],
    )

    origins = [
        ("library", LIBRARY_ORIGIN_ID, LIBRARY_ORIGIN_NAME, LIBRARY_ACCESS_NODE),
        ("dorm1", DORM1_ORIGIN_ID, DORM1_ORIGIN_NAME, DORM1_ACCESS_NODE),
    ]
    places = load_json(OUTPUT_PATH.with_name("application-places.json"))["places"]
    access = {place["id"]: place["routingPosition"] for place in places
              if place["kind"] == "CAMPUS" and place.get("routingPosition")}
    for place_id, (key, name) in TRIAL_ORIGINS.items():
        origins.append((key, place_id, name, access[place_id]["pointId"]))
    if set(access) != {origin[1] for origin in origins}:
        raise RuntimeError("可算路起点与接驳起点不一致")
    for _, place_id, _, node_id in origins:
        point = access[place_id]
        if (point["pointId"] != node_id or point["coordinateSystem"] != "WGS84"
                or any(point[k] != nodes[node_id][k] for k in ("longitude", "latitude"))):
            raise RuntimeError(f"{place_id} 的接入点与路网不一致")
    gates = load_json(CAMPUS_WEB_PATH)["gates"]
    connectors = [library_connector, dorm1_connector]
    for origin in origins:
        for gate in gates:
            if gate["id"] == WEST_TURNSTILE_ID or (gate["id"] == EAST_GATE_ID and origin[1] not in TRIAL_ORIGINS):
                continue
            _, path = shortest_path(adjacency, nodes, origin[3], gate.get("routeNodeId", gate["id"]))
            connectors.append(trial_connector(nodes, path, origin, gate))
    turnstile = next(gate for gate in gates if gate["id"] == WEST_TURNSTILE_ID)
    for origin in origins:
        _, path = shortest_path(adjacency, nodes, origin[3], WEST_TURNSTILE_ROAD_NODE)
        path.append((WEST_TURNSTILE_ROAD_NODE, WEST_TURNSTILE_EXIT_NODE, turnstile_link))
        connectors.append(trial_connector(nodes, path, origin, turnstile))
    validate_connectors(connectors, gates, origins)

    payload = {
        "dataVersion": DATA_VERSION,
        "description": f"{len(origins)} 个楼外起点至 {len(gates)} 个出校点的步行接驳，耗时按 {WALKING_SPEED_MPS} m/s 估算。",
        "connectors": connectors,
    }
    OUTPUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    with OUTPUT_PATH.open("w", encoding="utf-8") as handle:
        json.dump(payload, handle, ensure_ascii=False, indent=2)
        handle.write("\n")

    print(f"已写入 {OUTPUT_PATH}")
    print(f"dataVersion={DATA_VERSION}, connectors={len(connectors)}")
    for connector in connectors:
        status = connector["verificationStatus"]
        if connector["segments"]:
            print(
                f"- {connector['id']}: status={status} origin={connector['originId']} gate={connector['gateId']} "
                f"walkMeters={connector['walkMeters']} durationSeconds={connector['durationSeconds']} "
                f"segments={len(connector['segments'])} reason={connector['unavailableReasonCode']}"
            )
            for segment in connector["segments"]:
                print(
                    f"    {segment['segmentId']} order={segment['order']:>2} "
                    f"len={segment['lengthMeters']:>7.2f} sec={segment['durationSeconds']:>4} "
                    f"status={segment['passabilityStatus']:<18} highway={segment['highway']:<13} "
                    f"way={next(iter(segment['osmWayIds']), '应用接驳')}"
                )
        else:
            print(f"- {connector['id']}: status={status} reason={connector['unavailableReasonCode']}")


if __name__ == "__main__":
    main()
