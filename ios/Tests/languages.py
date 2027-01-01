"""Finds texts that a language of the app lacks, and lost places to fill in: python3 ios/Tests/languages.py"""
import json, pathlib, plistlib, re, sys

RES = pathlib.Path(__file__).resolve().parent.parent / "App" / "Resources"
LINE = re.compile(r'^"((?:[^"\\]|\\.)+)" = "((?:[^"\\]|\\.)*)";$')
FORMS = {"zero", "one", "two", "few", "many", "other"}
bad = []


def strings(path):
    found = {}
    for n, line in enumerate(path.read_text("utf-8").splitlines(), 1):
        m = LINE.match(line)
        if not m: bad.append(f"{path.parent.name}/{path.name}:{n} cannot be read")
        elif m[1] in found: bad.append(f"{path.parent.name}/{path.name}:{n} {m[1]} is there twice")
        else: found[m[1]] = m[2]
    return found


def holes(s):
    """The places to fill in. With one of them, %@ and %1$@ are the same."""
    return sorted(h.replace("1$", "") if len(re.findall(r"%(?:\d\$)?@", s)) == 1 else h for h in re.findall(r"%(?:\d\$)?@", s))


def shape(doc):
    # A translation says above the first heading that the English text decides, so the beginning may differ
    return [(k, [[b["type"] for b in s["blocks"]] for s in v["sections"]]) for k, v in sorted(doc.items())]


base = RES / "en.lproj"
code = "".join(p.read_text("utf-8") for p in (RES.parent).glob("*.swift"))
counted = plistlib.loads((base / "Localizable.stringsdict").read_bytes())
for folder in sorted(RES.glob("*.lproj")):
    name = folder.name
    for f in ("Localizable.strings", "InfoPlist.strings"):
        en, own = strings(base / f), strings(folder / f)
        bad += [f"{name}/{f} lacks {k}" for k in en if k not in own] + [f"{name}/{f}: {k} is not in English" for k in own if k not in en]
        bad += [f"{name}/{f}: {k} fills in other places" for k in en if k in own and holes(en[k]) != holes(own[k])]
    own = plistlib.loads((folder / "Localizable.stringsdict").read_bytes())
    if set(own) != set(counted): bad.append(f"{name}/Localizable.stringsdict: {sorted(set(own) ^ set(counted))}")
    for k, v in own.items():
        forms = {x for x in v["n"] if x in FORMS}
        if "other" not in forms or "%ld" not in v["n"]["other"]: bad.append(f"{name}: {k} needs the form 'other' with %ld")
    if shape(json.loads((folder / "legal.json").read_text("utf-8"))) != shape(json.loads((base / "legal.json").read_text("utf-8"))): bad.append(f"{name}/legal.json has other parts than the English one")
bad += [f"no English text for {k}" for k in sorted(set(re.findall(r'\btr\("(\w+)"', code))) if k not in strings(base / "Localizable.strings") and k not in counted]
print("\n".join(bad) or "all languages are complete")
sys.exit(bool(bad))
