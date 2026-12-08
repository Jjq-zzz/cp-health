import json, io, re, glob, sys, os
sys.stdout.reconfigure(encoding="utf-8")
print(f"{'文件':<28} {'标准号':<18} {'条款数':>4}  verified")
print("-"*66)
total = 0
for p in sorted(glob.glob("data/standards/*.md")):
    if os.path.basename(p).startswith("_"): continue
    raw = io.open(p, encoding="utf-8").read()
    m = re.match(r"^---\n(.*?)\n---\n(.*)$", raw, re.S)
    if not m:
        print(f"{os.path.basename(p):<28} <无YAML头>"); continue
    hdr = dict(re.findall(r"^(\w+):\s*(.*)$", m.group(1), re.M))
    n = len(re.findall(r"^## ", m.group(2), re.M))
    total += n
    print(f"{os.path.basename(p):<28} {hdr.get('std','?'):<18} {n:>4}  {hdr.get('verified')}")
print("-"*66)
print(f"合计条款：{total} 条（要求 ≥15）")
d = json.load(io.open("data/params.json", encoding="utf-8"))
print("params.json OK，矽尘限值：", d["dustLimits"]["silicaDust"]["totalDustPcTwaMgPerM3"])
