# 交大智行｜犀浦校区公开数据包

采集于 **2026-11-03**。包括犀浦校区公开建筑和生活设施目录、校园及周边 OSM 地图、邻近校门的交通点、历史校车时刻和施工通知。

## 先使用哪些文件

| 用途 | 文件 | 本次记录数 | 当前可用程度 |
|---|---|---:|---|
| 地点检索、选择器、自然语言地点识别 | [官方地点目录](cleaned/official_places.csv) / [JSON](cleaned/official_places.json) | 199 | 名称可用；位置坐标系待核实 |
| “一教、八教”等项目搜索词 | [地点别名](cleaned/place_aliases.csv) | 227 | 搜索辅助；同名须让用户消歧 |
| 首版演示地点候选 | [10个MVP候选地点](cleaned/mvp_seed_candidates.csv) / [JSON](cleaned/mvp_seed_candidates.json) | 10 | WGS84位置可画图，需补楼宇入口和接路边 |
| 校园地图点位 | [OSM校园地点与设施](cleaned/osm_campus_places.csv) | 274 | 有来源坐标；含未命名设施，未核验现状 |
| 建筑底图 | [建筑数据](cleaned/osm_buildings.csv) / [GeoJSON轮廓](geojson/osm_buildings.geojson) | 97 | 建筑轮廓和代表点 |
| 校门选择 | [具名校门候选点](cleaned/campus_gate_candidates.csv) | 6 | 含 2 个东门方向节点 |
| 校内道路底图 | [道路GeoJSON](geojson/osm_campus_roads.geojson) | 309 | 道路要素 |
| 路线算法原型 | [候选节点](cleaned/graph_nodes_candidates.csv) / [候选边](cleaned/graph_edges_candidates.csv) | 1294 / 1517 | 保留权限标记；入口、校门和通行性核实后再启用 |
| 校园到城市接驳 | [周边交通点](cleaned/nearby_transit_osm.csv) / [官方站点线索](cleaned/official_transit_references.csv) | 24 / 16 | 站点、站台、停车位置和出口 |
| 新楼、食堂、地图校门等补充名称 | [补充名称](cleaned/official_supplementary_names.csv) | 23 | 名称记录 |
| 历史校车 | [2022 年时刻](cleaned/historical_shuttle_departures_2022.csv) / [2025 年变更](cleaned/shuttle_changes_2025.csv) | 36 / 4 | 按年份保存 |
| 施工提示卡 | [施工通知](cleaned/construction_notices.csv) | 1 | 施工计划 |

各表存在交集。OSM 校园记录包含未命名设施，官方宿舍目录按组团记录。

## 文件夹结构

```text
校园数据/
├── README.md                    从这里开始
├── 数据字典与导入说明.md          字段、坐标和Java/MySQL导入约定
├── 数据质量与待核实.md            能做什么、还缺什么
├── sources.json                 S01–S11来源、日期、链接及用途
├── dataset_summary.json         各表数量及路径，便于其他Agent发现数据
├── 字段清单.json                 字段类型、缺失值数量
├── maps/                        两份官方校园地图与施工示意图
├── cleaned/                     UTF-8 CSV与等价JSON
├── geojson/                     WGS84校园边界、道路、建筑和点位
├── 待核实清单.csv                16项待核实事项
└── 待核实清单.json               同上，便于程序读取
```

### 地图与来源

- 校园地图包括[官网展示图](maps/official_map_current.jpg)和[2023 年总平面图](maps/official_map_2023.jpg)。
- [施工打围示意图](maps/official_construction_plan.jpg)对应施工通知，未做地理配准。
- [来源登记表](sources.json)记录 S01–S11 的公开链接、日期和用途。表内 `source_id`、官方记录编号和 OSM 对象编号可用于追溯。

## 清洗做了什么

1. 保留来源名称，统一检索名称的 Unicode、空格和括号格式。未知数据保留 `null`。
2. 官方目录原有27条建筑/组团、173条公开设施。逐分类核对173条设施与平台公布数量一致；仅合并1组名称、类别、坐标完全相同的重复设施，最终199条。去重保留所有原始记录编号。
3. 别名分为来源名称和项目搜索词。同名站台、同名校门保留独立记录。
4. OSM 道路按相邻节点拆边，保留权重、权限、桥隧和层级，标记 18 条跨校界路段。校外同名设施单独保存。
5. OSM 使用 WGS84，官方矢量坐标保留 `UNDECLARED`，地理坐标列排除原图示意位置。
6. 历史校车、班次变更、施工计划和接驳记录分别存表。
7. 主键、外键、坐标、分类、重复、距离和文件哈希的检查结果见[数据质量说明](数据质量与待核实.md)。

## 与当前项目的关系

本包存放来源快照。图书馆和天佑斋 1 号楼至六座校门的应用接驳在[后端数据目录](../../backend/src/main/resources/data/)维护。来源数据待办见[数据质量说明](数据质量与待核实.md)。

## 后续更新

更新时按 `sources.json` 核对公开来源，保存新旧数据版本。应用运行时读取本地数据。

## 使用与归属

OSM相关文件保留 **© OpenStreetMap contributors**，数据许可为[ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/)，展示时应链接[OpenStreetMap版权页](https://www.openstreetmap.org/copyright)，分发衍生数据库时遵守许可要求。

学校官网图件、文章和目录的许可未标注，与 OSM 数据分开保存。
