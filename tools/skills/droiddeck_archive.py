import argparse
import datetime
import json
import pathlib
import re
import subprocess
import xml.etree.ElementTree as ElementTree

OWNER, NAME = "Droid-Deck", "DroidDeck"
SKIPPED = re.compile(r"^(ci|docs|chore|test|tests|build|l10n|refactor|style|revert|website)\b", re.I)
SYMPTOM = re.compile(r"^#+\s*(what was wrong|what is wrong|problem|the problem|symptoms?|bug|cause|root cause|why|what happened|issue)\b.*$", re.I | re.M)
GUIDES = """phantom-processes low-memory game-environment stores mali-venus anti-cheat flatpak added-games non-steam-games
steam-focus-debugging x86-64-steam-client arm64-steam-client steam-webhelper-graphics steam-display-scaling steam-touch-controls
battlenet-store ea-store xbox-store ubisoft-launch session-snapshots boot-movies vram-budget steam-game-imports session-efficiency
quest smart-glasses-support nexus-mods arm-v8.0-steam-client frontend-integration android-apps-in-steam""".split()
COMPONENTS = "Components › Default profile, or the profile of one game"
SCREENS = {
    COMPONENTS: "comp_game_fex comp_game_fex_custom comp_proton comp_game_dxvk comp_game_vkd3d game_env_title sync_backend_title force_ssbs_title",
    "Components": "comp_runtime_driver comp_display_driver comp_import_turnip comp_import_adrenotools comp_check_drivers comp_check_nightlies wincomp_title",
    "Settings › Overview › Linux runtime": "runtime_repair",
    "Tabs › Storage": "storage_clean_up_title",
    "Library › the game": "edit_launch_options game_no_steam_title game_res_title game_upscaler_title",
}
ROW = re.compile(r"\b(?:Toggle|Settings|Choice|Resolution|Slider|Action)Row\(")
TAB = re.compile(r"\btab == SheetTab\.(\w+)")
SHEET = "Steam or Desktop options (swipe up)"
WORKSHOP = re.compile(r"\b(test|capture|validat|build|review|evidence|measure|bench|code|files changed|credits?|proof|status|todo|plan|references?|sources?|licen|repl[ai]y|checklist)", re.I)
TOOLING = re.compile(r"\b(claude|codex|chatgpt|anthropic|copilot|coding agents?)\b", re.I)
HIDDEN = {"agent", "ai", "claude", "codex"}
TEXT, ISSUE_TEXT, GUIDE_TEXT, FEWEST = 360, 200, 520, 80


def github(query, cursor=None):
    command = ["gh", "api", "graphql", "-f", f"query={query}"] + (["-f", f"cursor={cursor}"] if cursor else [])
    return json.loads(subprocess.run(command, capture_output=True, text=True, check=True).stdout)["data"]["repository"]


def pages(selection):
    cursor = None
    while True:
        query = 'query($cursor:String){repository(owner:"%s",name:"%s"){page:%s}}' % (OWNER, NAME, selection)
        page = github(query, cursor)["page"]
        yield from page["nodes"]
        if not page["pageInfo"]["hasNextPage"]:
            return
        cursor = page["pageInfo"]["endCursor"]


def plain(text):
    text = re.sub(r"<!--.*?-->|```.*?```|<[^>]+>", " ", text or "", flags=re.S)
    text = re.sub(r"!?\[([^\]]*)\]\([^)]*\)", r"\1", text)
    text = re.sub(r"\b\d{17,19}\b|\b(?:192\.168|10\.\d+)\.\d+\.\d+\b", "…", text)
    text = re.sub(r"https?://\S+|\S+@\S+\.\S+|(?<!\w)@[\w-]+", "", text)
    text = "\n".join(line for line in text.splitlines() if not line.lstrip().startswith("|"))
    return re.sub(r"\s+", " ", re.sub(r"[*`>#_]+|^\s*[-+]\s|\[[ x]\]", " ", text, flags=re.M)).strip()


def symptom(body):
    body = body or ""
    found = SYMPTOM.search(body)
    return plain(body[found.end():]) if found else plain(re.sub(r"^#+.*$", "", body, flags=re.M))


def reports():
    for pull in pages("pullRequests(states:MERGED,first:100,after:$cursor){pageInfo{hasNextPage endCursor} nodes{number title mergedAt body}}"):
        if not SKIPPED.match(pull["title"]):
            yield {"number": pull["number"], "title": plain(pull["title"]), "body": symptom(pull["body"])[:TEXT], "state": "closed", "pull_request": {"merged_at": pull["mergedAt"]}}
    for issue in pages("issues(first:100,after:$cursor){pageInfo{hasNextPage endCursor} nodes{number title state stateReason closedAt body}}"):
        if issue["stateReason"] in ("NOT_PLANNED", "DUPLICATE"):
            continue
        entry = {"number": issue["number"], "title": plain(issue["title"]), "body": symptom(issue["body"])[:ISSUE_TEXT]}
        if issue["state"] == "CLOSED":
            entry.update(state="closed", state_reason=(issue["stateReason"] or "").lower(), closed_at=issue["closedAt"])
        yield entry


def releases():
    nodes = pages("releases(first:100,after:$cursor){pageInfo{hasNextPage endCursor} nodes{tagName publishedAt isPrerelease isDraft}}")
    return [{"tag_name": r["tagName"], "published_at": r["publishedAt"], "prerelease": r["isPrerelease"]} for r in nodes if not r["isDraft"]]


def settings(source):
    folder = source / "app/src/main"
    strings = {}
    for item in ElementTree.parse(folder / "res/values/strings.xml").getroot().iter("string"):
        strings[item.get("name")] = re.sub(r"\\(['\"@?])", r"\1", "".join(item.itertext())).replace("\\n", " ").strip()
    index = next((folder / "java").rglob("SettingsIndex.kt")).read_text()
    keys = {}
    for key in re.findall(r"R\.string\.(\w+)", index):
        keys.setdefault(strings.get(key), []).append(key)
    def about(keys):
        hints = [strings[f"{key}_{end}"] for key in keys for end in ("hint", "desc", "body", "lede", "on", "detail", "note") if f"{key}_{end}" in strings]
        text = min(hints, key=len) if hints else ""
        return "" if "%" in text else text[:200]

    out = []
    for line in (source / "docs/settings-map.md").read_text().splitlines():
        cells = [cell.strip() for cell in line.strip().strip("|").split("|")]
        if not line.startswith("|") or len(cells) < 3 or cells[0] in ("Setting", "---"):
            continue
        words = ", ".join(word for word in cells[2].split(", ") if word not in HIDDEN)
        out.append({"name": cells[0], "where": re.sub(r"\s*\(`.*?`\)", "", cells[1]), "words": words, "about": about(keys.get(cells[0], []))})
    known = {(item["name"], item["where"]) for item in out}

    def add(key, where):
        name = strings.get(key)
        if name and "%" not in name and (name, where) not in known:
            known.add((name, where))
            out.append({"name": name, "where": where, "about": about([key])})

    for where, names in SCREENS.items():
        for key in names.split():
            add(key, where)
    code = next((folder / "java").rglob("ModeSettingsDialog.kt")).read_text()
    marks = [(m.start(), m[1].replace("_", " ").capitalize()) for m in TAB.finditer(code)]
    for row in ROW.finditer(code):
        tab = next((name for at, name in reversed(marks) if at < row.start() and "\n}\n" not in code[at:row.start()]), None)
        key = re.search(r"R\.string\.(\w+)", code[row.end():row.end() + 160])
        if tab and key:
            add(key[1], f"{SHEET} › {tab}")
    return out


def guides(source):
    for name in GUIDES:
        path = next((p for p in (source / "docs" / f"{name}.md", source / "docs/development" / f"{name}.md") if p.exists()), None)
        if path is None:
            continue
        text = path.read_text()
        title = re.search(r"^#\s+(.+)$", text, re.M)
        for part in re.split(r"^(?=##\s)", re.sub(r"^#\s+.+$", "", text, count=1, flags=re.M), flags=re.M):
            heading = re.match(r"##\s+(.+)", part)
            body = plain(part[heading.end():] if heading else part)
            if len(body) >= FEWEST and not (heading and WORKSHOP.search(heading[1])):
                label = plain(title[1] if title else name) + (f": {plain(heading[1])}" if heading else "")
                yield {"title": label, "file": str(path.relative_to(source)), "text": body[:GUIDE_TEXT]}


def main():
    options = argparse.ArgumentParser()
    options.add_argument("source", type=pathlib.Path)
    options.add_argument("output", type=pathlib.Path)
    chosen = options.parse_args()
    archive = {
        "built": datetime.date.today().isoformat(),
        "releases": releases(),
        "settings": settings(chosen.source),
        "guides": [item for item in guides(chosen.source) if not TOOLING.search(f"{item['title']} {item['text']}")],
        "reports": [item for item in reports() if not TOOLING.search(f"{item['title']} {item['body']}")],
    }
    lists = {key: value for key, value in archive.items() if isinstance(value, list)}
    rows = [f"{json.dumps(key)}:[\n" + ",\n".join(json.dumps(item, ensure_ascii=False, separators=(",", ":")) for item in value) + "\n]" for key, value in lists.items()]
    chosen.output.write_text("{" + f'"built":"{archive["built"]}",\n' + ",\n".join(rows) + "}\n")
    print(", ".join(f"{len(value)} {key}" for key, value in lists.items()), f"{chosen.output.stat().st_size // 1024} KB")


if __name__ == "__main__":
    main()
