import argparse
import hashlib
import json
import pathlib
import zipfile

FORMAT = 1
ALLOWED = {".md", ".json"}


def files_of(folder):
    found = sorted(path for path in folder.rglob("*") if path.is_file())
    wrong = [str(path) for path in found if path.suffix not in ALLOWED or path.is_symlink()]
    if wrong:
        raise SystemExit(f"Only {sorted(ALLOWED)} files are allowed: {wrong}")
    return found


def digest(folder, files):
    total = hashlib.sha256()
    for path in files:
        body = path.read_bytes()
        total.update(f"{path.relative_to(folder)}\0{len(body)}\0".encode())
        total.update(body)
    return total.hexdigest()


def build(folder, output, base, published):
    about = json.loads((folder / "set.json").read_text())
    if about["id"] != folder.name or not list((folder / "skills").glob("*.md")):
        raise SystemExit(f"{folder} needs a matching id and at least one skill")
    files = files_of(folder)
    content = digest(folder, files)
    before = published.get(about["id"])
    if before and before["content"] == content and before.get("format") == FORMAT:
        return before
    version = before["version"] + 1 if before else 1
    logs = folder / "logs.json"
    marks = json.loads(logs.read_text()) if logs.exists() else {}
    about.update(version=version, format=FORMAT)
    about.update({key: marks[key] for key in ("mention", "files", "content") if key in marks})
    about["lines"] = about.pop("content", [])
    name = f"{about['id']}-{version}.zip"
    with zipfile.ZipFile(output / name, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as packed:
        for path in files:
            body = json.dumps(about, ensure_ascii=False).encode() if path.name == "set.json" else path.read_bytes()
            packed.writestr(zipfile.ZipInfo(str(path.relative_to(folder)), (2026, 1, 1, 0, 0, 0)), body, zipfile.ZIP_DEFLATED, 9)
    body = (output / name).read_bytes()
    return {**about, "url": f"{base}/{name}", "bytes": len(body), "sha256": hashlib.sha256(body).hexdigest(), "content": content}


def main():
    options = argparse.ArgumentParser()
    options.add_argument("output", type=pathlib.Path)
    options.add_argument("--base", required=True)
    options.add_argument("--published", type=pathlib.Path)
    chosen = options.parse_args()
    chosen.output.mkdir(parents=True, exist_ok=True)
    published = {}
    if chosen.published and chosen.published.exists():
        published = {item["id"]: item for item in json.loads(chosen.published.read_text())["sets"]}
    folders = sorted(path.parent for path in pathlib.Path("skill-sets").glob("*/set.json"))
    sets = [build(folder, chosen.output, chosen.base, published) for folder in folders]
    (chosen.output / "skill-sets.json").write_text(json.dumps({"sets": sets}, ensure_ascii=False, indent=1) + "\n")
    for item in sets:
        print(item["id"], "version", item["version"], item["bytes"], "bytes", "unchanged" if item == published.get(item["id"]) else "new")


if __name__ == "__main__":
    main()
