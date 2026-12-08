"""对原版每个方块逐面拼回切段 UV，拒绝缺面、重叠和越界。"""
import collections
import json
import math
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
# 按 PA 四足骨架注册的几何（MobGeometryAssets 里 rig 写 quadruped 的那几份）。
QUADRUPED = {"geometry.mob.ravager"}


def pixels(rect):
    u,v,w,h = rect
    # 四分之一像素网格同时覆盖骷髅半像素指段和镜像面。
    left,right = sorted((round(u*4),round((u+w)*4)))
    top,bottom = sorted((round(v*4),round((v+h)*4)))
    return [(x,y) for x in range(left,right) for y in range(top,bottom)]


class VanillaGeometryTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.sources = json.loads((ROOT/"build/vanilla-models.json").read_text())
        cls.geometries = json.loads((ROOT/"src/main/resources/assets/kizuna_players_animation_mobs/geo/mob_skeletons.geo.json").read_text())["minecraft:geometry"]

    def test_every_split_uv_reassembles_original_cuboid(self):
        for geometry in self.geometries:
            description = geometry["description"]
            width,height = description["texture_width"],description["texture_height"]
            actual = collections.defaultdict(collections.Counter)
            for bone in geometry["bones"]:
                for cube in bone.get("cubes",[]):
                    for face in cube["uv"].values():
                        actual[cube["source"]].update(pixels(face["uv"]+face["uv_size"]))
            for source_id,uv in actual.items():
                model,part,index = source_id.split(":")
                source = next(c for c in self.sources[model] if c["part"] == part and c["index"] == int(index))
                expected = collections.Counter()
                vertices = source["vertices"]
                for i in range(0,len(vertices),4):
                    quad = vertices[i:i+4]
                    us,vs = [p["uv"][0]*width for p in quad],[p["uv"][1]*height for p in quad]
                    expected.update(pixels([min(us),min(vs),max(us)-min(us),max(vs)-min(vs)]))
                with self.subTest(geometry=description["identifier"],source=source_id):
                    self.assertEqual(expected,uv)

    def test_geometry_covers_required_bones_and_exact_limb_volume(self):
        names = {"root","pelvis","waist","chest","head"}
        names |= {side+"_"+part for side in ("r","l") for part in
                  ("upper_arm","forearm","hand","thumb","fingers_a","fingers_b","item","thigh","shin","foot","toe")}
        quadruped = {"root","hips","chest","neck","head","jaw","l_ear","r_ear","tail_a","tail_b"}
        quadruped |= {f"{side}_{leg}_{segment}" for side in ("l","r") for leg in ("fore","hind")
                      for segment in ("upper","lower","foot")}
        for geometry in self.geometries:
            with self.subTest(geometry=geometry["description"]["identifier"]):
                expected = quadruped if geometry["description"]["identifier"] in QUADRUPED else names
                self.assertEqual(expected,{b["name"] for b in geometry["bones"]})
                volumes = collections.defaultdict(float)
                for bone in geometry["bones"]:
                    for cube in bone.get("cubes",[]):
                        x,y,z = cube["size"]
                        if cube["part"].startswith("head/mushrooms/"):
                            self.assertEqual(1, sum(value == 0 for value in (x,y,z)))
                            self.assertEqual({"north", "south"}, set(cube["uv"]))
                        else:
                            self.assertGreater(min(x,y,z),0)
                        volumes[cube["source"]] += x*y*z
                for source_id,volume in volumes.items():
                    model,part,index = source_id.split(":")
                    source = next(c for c in self.sources[model] if c["part"] == part and c["index"] == int(index))
                    size = [source["max"][i]-source["min"][i] for i in range(3)]
                    inflation = source["min"][0] - min(v["position"][0] for v in source["vertices"])
                    if inflation < 0:
                        # 女巫鼻痣的收缩已烘焙，体积应等于原版实际顶点围成的体积。
                        size = [value + 2 * inflation for value in size]
                    self.assertAlmostEqual(size[0]*size[1]*size[2],volume,places=4,msg=source_id)

    def test_golem_part_paths_come_from_vanilla_export(self):
        # 渲染器按 part 路径逐级 getChild；路径对不上会在渲染线程抛异常（D4 审查重 1），傀儡几何只许用原版导出里的路径。
        geometries = {g["description"]["identifier"].split(".")[-1]:g for g in self.geometries}
        for name in ("iron_golem","copper_golem","ravager"):
            exported = {c["part"] for c in self.sources[name]}
            used = {c["part"] for b in geometries[name]["bones"] for c in b.get("cubes",[])}
            with self.subTest(geometry=name):
                self.assertEqual(exported,used)
        self.assertIn("body/right_arm",{c["part"] for c in self.sources["copper_golem"]})

    def test_ravager_parts_land_on_their_own_bones(self):
        # 原版 body 前块归胸、后块归胯；mouth 归下颌；角、鼻跟头；每条腿切成上、下、蹄三段；耳、尾是空骨。
        ravager = next(g for g in self.geometries if g["description"]["identifier"] == "geometry.mob.ravager")
        bones = {b["name"]:b for b in ravager["bones"]}
        def sources(bone):
            return {c["source"] for c in bones[bone].get("cubes",[])}
        self.assertEqual({"ravager:body:0"},sources("chest"))
        self.assertEqual({"ravager:body:1"},sources("hips"))
        self.assertEqual({"ravager:neck/head/mouth:0"},sources("jaw"))
        self.assertEqual({"ravager:neck/head:0","ravager:neck/head:1","ravager:neck/head/right_horn:0",
                          "ravager:neck/head/left_horn:0"},sources("head"))
        for empty in ("l_ear","r_ear","tail_a","tail_b"):
            self.assertNotIn("cubes",bones[empty])
        for side,vanilla in (("r","right"),("l","left")):
            for leg,word in (("fore","front"),("hind","hind")):
                parts = [bones[f"{side}_{leg}_{segment}"] for segment in ("upper","lower","foot")]
                self.assertTrue(all(len(p["cubes"]) == 1 for p in parts))
                self.assertEqual({f"ravager:{vanilla}_{word}_leg:0"},{p["cubes"][0]["source"] for p in parts})
                heights = [(p["cubes"][0]["origin"][1],p["cubes"][0]["size"][1]) for p in parts]
                self.assertEqual([(20,17),(4,16),(0,4)],heights)
                # 右侧在 PA 坐标 +X。
                self.assertEqual(8 if side == "r" else -8,parts[0]["pivot"][0])

    def test_ravager_rest_mesh_sits_where_vanilla_draws_it(self):
        # 不放剪辑时 PA 画出来的劫掠兽要和原版重合：每个原版部件变换后的包围盒，等于 PA 按几何（含方块自身的转角）
        # 摆出的切段包围盒。坐标换到 PA 网格空间：x 同模型、y = 24 - 模型 y、z 同模型；方块转角照 PA Skeleton 的
        # translate(-px,py,pz)·rotateZYX(-rz,ry,-rx)·translate(px,-py,-pz)。
        def rotate(axis, angle, p):
            c, s = math.cos(angle), math.sin(angle)
            x, y, z = p
            if axis == "x":
                return (x, c*y - s*z, s*y + c*z)
            if axis == "y":
                return (c*x + s*z, y, -s*x + c*z)
            return (c*x - s*y, s*x + c*y, z)
        vanilla = collections.defaultdict(list)
        for cube in self.sources["ravager"]:
            m = cube["transform"]
            for x in (cube["min"][0], cube["max"][0]):
                for y in (cube["min"][1], cube["max"][1]):
                    for z in (cube["min"][2], cube["max"][2]):
                        world = [m[i]*x + m[4+i]*y + m[8+i]*z + m[12+i] for i in range(3)]
                        vanilla[cube["part"]].append((world[0], 24 - world[1], world[2]))
        ravager = next(g for g in self.geometries if g["description"]["identifier"] == "geometry.mob.ravager")
        drawn = collections.defaultdict(list)
        for bone in ravager["bones"]:
            for cube in bone.get("cubes", []):
                (ox, oy, oz), (sx, sy, sz) = cube["origin"], cube["size"]
                for x in (-(ox + sx), -ox):
                    for y in (oy, oy + sy):
                        for z in (oz, oz + sz):
                            p = (x, y, z)
                            if "rotation" in cube:
                                px, py, pz = cube["pivot"]
                                rx, ry, rz = (math.radians(v) for v in cube["rotation"])
                                p = (p[0] + px, p[1] - py, p[2] - pz)
                                p = rotate("z", -rz, rotate("y", ry, rotate("x", -rx, p)))
                                p = (p[0] - px, p[1] + py, p[2] + pz)
                            drawn[cube["part"]].append(p)
        self.assertEqual(set(vanilla), set(drawn))
        for part, points in vanilla.items():
            for axis in range(3):
                with self.subTest(part=part, axis=axis):
                    self.assertAlmostEqual(min(p[axis] for p in points), min(p[axis] for p in drawn[part]), places=3)
                    self.assertAlmostEqual(max(p[axis] for p in points), max(p[axis] for p in drawn[part]), places=3)

    def test_distinct_head_details_and_overlay_dilation(self):
        geometries = {g["description"]["identifier"].split(".")[-1]:g for g in self.geometries}
        def head(name):
            return next(b for b in geometries[name]["bones"] if b["name"] == "head")["cubes"]
        self.assertTrue(any(c["part"] == "head/nose" for c in head("villager")))
        self.assertTrue(any(c["part"] == "head/nose/mole" for c in head("witch")))
        self.assertTrue(any(c["part"].startswith("head/hat") for c in head("witch")))
        ears = [c for c in head("piglin") if c["part"].endswith("_ear")]
        self.assertEqual(2,len(ears))
        self.assertEqual({-30,30},{round(c["rotation"][2]) for c in ears})
        mushrooms = [c for c in head("bogged") if c["part"].startswith("head/mushrooms/")]
        self.assertEqual(6, len(mushrooms))
        self.assertTrue(all(abs(c["inflate"]-0.2)<1e-5
                            for b in geometries["bogged_overlay"]["bones"] for c in b.get("cubes",[])))
        for name in ("drowned_overlay","stray_overlay"):
            self.assertTrue(all(abs(c["inflate"]-0.25)<1e-5 for b in geometries[name]["bones"] for c in b.get("cubes",[])))


if __name__ == "__main__":
    unittest.main()
