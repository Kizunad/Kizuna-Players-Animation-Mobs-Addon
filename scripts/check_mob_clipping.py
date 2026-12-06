"""逐帧查生物剪辑的穿模：按 PA-Mobs 骨架几何（mob_skeletons.geo.json）算各部件定向盒的相交深度。

用法：
  python3 scripts/check_mob_clipping.py --pa ~/Code/wt-pa-golem \\
      --case iron_golem:golem_heave --case copper_golem:golem_copper_heave [--hz 20] [--tolerance 0.5] \\
      [--markdown out.md] [--json out.json]

- 几何取本仓 geo/mob_skeletons.geo.json 里的 geometry.mob.<mob>；剪辑取 PA 树里的 <clip>.animation.json，
  正向运动学用 PA 的 scripts/animation_analysis.py（和 PA 动作门禁同一套），所以骨名必须是 PA 的 27 根骨。
- 部件分组：头（含鼻子）、避雷针（铜傀儡头上的两块）、躯干（胯、腰、胸）、左右臂（上臂、前臂、手和手指）、
  左右腿（大腿、小腿、脚）。同组内不查；不同组的每一对方块都查。
- 关节处的固定重叠：先在静止姿势（不放剪辑）下算同一对方块的重叠，作为这对的基线；每帧的重叠减去基线，
  超过 --tolerance 像素才算穿模。所以肩、胯这类本来就贴着或略交的地方不会误报，但动起来压得更深会报。
- 直接相连的两块（关节）阈值另给 --joint-tolerance，默认 1 像素。
- 退出码：有超阈值的帧时为 1，否则 0。
- `--config scripts/mob_clipping_cases.json` 按清单查，容差按生物给；Gradle 的 checkMobClipping（挂在 check 上）就这么跑。
  MobClipSubstitutesTest 核对清单盖住了替换表里的每一段剪辑，新加替换剪辑要同时进清单。
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

GEO = Path(__file__).resolve().parent.parent / "src/main/resources/assets/kizuna_players_animation_mobs/geo/mob_skeletons.geo.json"

GROUPS = {
    "pelvis": "躯干", "waist": "躯干", "chest": "躯干", "head": "头",
    **{f"{side}_{part}": f"{'右' if side == 'r' else '左'}臂"
       for side in "rl" for part in ("upper_arm", "forearm", "hand", "thumb", "fingers_a", "fingers_b")},
    **{f"{side}_{part}": f"{'右' if side == 'r' else '左'}腿"
       for side in "rl" for part in ("thigh", "shin", "foot", "toe")},
}
PART_NAMES = {"pelvis": "胯", "waist": "腰", "chest": "胸", "head": "头", "upper_arm": "上臂", "forearm": "前臂",
              "hand": "手", "thumb": "拇指", "fingers_a": "手指", "fingers_b": "手指", "thigh": "大腿",
              "shin": "小腿", "foot": "脚跟", "toe": "脚尖"}


def part_label(bone: str, index: int, rod: bool) -> str:
    if rod:
        return "避雷针"
    if bone == "head":
        return "头" if index == 0 else "鼻子"
    side, _, part = bone.partition("_")
    if side in ("r", "l") and part in PART_NAMES:
        return f"{'右' if side == 'r' else '左'}{PART_NAMES[part]}"
    return PART_NAMES.get(bone, bone)


def skeleton_from_geo(geometry: dict) -> dict:
    """把基岩版几何换成 PA 的 bbmodel 坐标（x 取反），交给 SkeletonModel 读。"""
    children: dict[str | None, list[str]] = {}
    bones = {bone["name"]: bone for bone in geometry["bones"]}
    for bone in geometry["bones"]:
        children.setdefault(bone.get("parent"), []).append(bone["name"])
    elements = []
    meta = {}

    def outline(name: str) -> dict:
        bone = bones[name]
        pivot = bone.get("pivot", [0, 0, 0])
        uuids = []
        for index, cube in enumerate(bone.get("cubes", [])):
            ox, oy, oz = cube["origin"]
            sx, sy, sz = cube["size"]
            uuid = f"{name}#{index}"
            # 铜傀儡头上第 3、4 块在头顶以上，是避雷针。
            rod = name == "head" and oy >= pivot[1] + 5 and sx < 5
            elements.append({"uuid": uuid, "type": "cube", "name": uuid,
                             "from": [-(ox + sx), oy, oz], "to": [-ox, oy + sy, oz + sz]})
            meta[uuid] = (name, part_label(name, index, rod), "避雷针" if rod else GROUPS.get(name, name))
            uuids.append(uuid)
        return {"name": name, "uuid": f"bone:{name}", "origin": [-pivot[0], pivot[1], pivot[2]],
                "children": uuids + [outline(child) for child in children.get(name, [])]}

    roots = [outline(name) for name in children.get(None, [])]
    return {"outliner": roots, "elements": elements}, meta


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--pa", type=Path, required=True, help="PA（Kizuna-Players-Animation）树")
    parser.add_argument("--case", action="append", default=[], help="<mob>:<clip id>，可给多次")
    parser.add_argument("--config", type=Path,
                        help="按清单查（check 任务用 scripts/mob_clipping_cases.json）：每种生物列剪辑和各自的容差")
    parser.add_argument("--hz", type=int, default=20, help="每秒采样帧数，默认 20（游戏刻）")
    parser.add_argument("--tolerance", type=float, default=0.5, help="超出静止基线多少像素算穿模")
    parser.add_argument("--joint-tolerance", type=float, default=1.0,
                        help="直接相连的两块（上臂和胸、大腿和胯、头和胸）超出基线多少像素才算穿模")
    parser.add_argument("--geo", type=Path, default=GEO)
    parser.add_argument("--animations", type=Path, help="剪辑目录，默认 PA 树里打包的 animations/（查生成产物时指过去）")
    parser.add_argument("--markdown", type=Path)
    parser.add_argument("--json", type=Path)
    args = parser.parse_args()

    sys.path.insert(0, str(args.pa / "scripts"))
    from animation_analysis import AnimationSampler, Transform, SkeletonModel, animation_key_from_file, load_json, sample_times
    from analyze_animation import _cube_obb, _obb_overlap

    geometries = {g["description"]["identifier"]: g for g in json.loads(args.geo.read_text())["minecraft:geometry"]}
    animations = args.animations or args.pa / "src/main/resources/assets/kizuna_players_animation/animations"
    # 每条：生物、剪辑、容差、关节容差。命令行 --case 用命令行容差；清单里的生物可各给容差，不给就用命令行的。
    cases = [(*case.split(":", 1), args.tolerance, args.joint_tolerance) for case in args.case]
    if args.config:
        for mob, entry in json.loads(args.config.read_text())["mobs"].items():
            cases += [(mob, clip, entry.get("tolerance", args.tolerance),
                       entry.get("joint_tolerance", args.joint_tolerance)) for clip in entry["clips"]]
    if not cases:
        parser.error("至少给一个 --case 或 --config")
    report = []
    for mob, clip, tolerance, joint_tolerance in cases:
        source, meta = skeleton_from_geo(geometries[f"geometry.mob.{mob}"])
        model = SkeletonModel(source)
        path = animations / f"{clip}.animation.json"
        sampler = AnimationSampler(model, load_json(path), animation_key_from_file(path, clip))
        cubes = [(element, meta[element["uuid"]]) for element in model.elements]
        pairs = [(a, b) for i, a in enumerate(cubes) for b in cubes[i + 1:] if a[1][2] != b[1][2]]
        # 关节：一块所在骨是另一块所在骨的父骨。方块骨架转关节时盒角必然擦进去一点，放宽到 --joint-tolerance。
        joint = {(a[0]["uuid"], b[0]["uuid"]) for a, b in pairs
                 if model.parent.get(a[1][0]) == b[1][0] or model.parent.get(b[1][0]) == a[1][0]}

        def overlaps(world):
            boxes = {element["uuid"]: _cube_obb(world[info[0]], element) for element, info in cubes}
            return {(a[0]["uuid"], b[0]["uuid"]): _obb_overlap(boxes[a[0]["uuid"]], boxes[b[0]["uuid"]])
                    for a, b in pairs}

        # 静止姿势用单位变换：几何本身就是模型空间坐标。
        rest = overlaps({bone: Transform() for bone in model.bones})
        frames = []
        for index, time in enumerate(sample_times(sampler, args.hz)):
            world, _ = sampler.forward_kinematics(time)
            hits = []
            for (ua, ub), depth in overlaps(world).items():
                excess = depth - rest[(ua, ub)]
                if excess > (joint_tolerance if (ua, ub) in joint else tolerance):
                    hits.append({"a": meta[ua][1], "b": meta[ub][1], "depth_px": round(depth, 2),
                                 "rest_px": round(rest[(ua, ub)], 2), "excess_px": round(excess, 2)})
            hits.sort(key=lambda hit: -hit["excess_px"])
            if hits:
                frames.append({"frame": index, "time_s": round(time, 3), "hits": hits})
        worst = max((hit["excess_px"] for frame in frames for hit in frame["hits"]), default=0.0)
        report.append({"mob": mob, "clip": clip, "frames_checked": len(sample_times(sampler, args.hz)),
                       "bad_frames": len(frames), "worst_px": worst, "tolerance_px": tolerance,
                       "joint_tolerance_px": joint_tolerance, "frames": frames})
        print(f"{mob:14s} {clip:28s} 超阈值 {len(frames):3d} 帧，最深 {worst:.2f}px")

    if args.json:
        args.json.write_text(json.dumps(report, ensure_ascii=False, indent=1))
    if args.markdown:
        args.markdown.write_text(render_markdown(report, args.tolerance, args.joint_tolerance, args.hz))
    return 1 if any(entry["bad_frames"] for entry in report) else 0


def render_markdown(report, tolerance, joint_tolerance, hz) -> str:
    lines = [f"按 {hz} 帧每秒采样，超出静止基线 {tolerance} 像素算穿模，直接相连的关节处放宽到 {joint_tolerance} 像素"
             "（1 像素 = 1/16 格；清单里给了生物自己容差的，按那种生物的）。", "",
             "| 生物 | 剪辑 | 查的帧数 | 穿模帧数 | 最深（超基线 px） | 穿模的部件对 |", "| --- | --- | --- | --- | --- | --- |"]
    for entry in report:
        pairs = {}
        for frame in entry["frames"]:
            for hit in frame["hits"]:
                key = f"{hit['a']}×{hit['b']}"
                first, last, deepest = pairs.get(key, (frame["frame"], frame["frame"], 0))
                pairs[key] = (min(first, frame["frame"]), max(last, frame["frame"]), max(deepest, hit["excess_px"]))
        summary = "；".join(f"{key} 第 {a}–{b} 帧 {d:.1f}" for key, (a, b, d) in
                           sorted(pairs.items(), key=lambda item: -item[1][2])) or "无"
        lines.append(f"| {entry['mob']} | `{entry['clip']}` | {entry['frames_checked']} | {entry['bad_frames']} | "
                     f"{entry['worst_px']:.2f} | {summary} |")
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    sys.exit(main())
