> **Status:** in progress. **Written:** 2026-12-20. **Branch:** main.

# Weekly reels: seven AURA reels from one session

## Goal
The user wants to post a reel about AURA every day so that more people find the product. They
asked for a system that keeps producing new reels: clean, few effects, with engaging hook lines
and researched scripts. Today each reel is a one-off. The 2026-11-05 reel went through four
script versions and has hand-timed scenes, so a daily pace is not possible.

Decided with the user:
- **Two series:** `dev` (Claude Code or any agent can control your phone over MCP) and
  `everyday` (tell your phone what to do and it does it).
- **Two layouts:** `demo` (a real phone recording) and `text` (a text-led explainer).
- **One session a week.** The user picks the hooks, approves the scripts and records the clips.
- **Platforms:** Instagram Reels, YouTube Shorts and X.
- **Look:** the website's light theme. **Voice:** voicegen, voice Puck, American English.
- **Research:** free web sources only.
- **Success:** views and shares per reel go up, and the hooks that do best get reused.

## End product
On Sunday the user types `/weekly-reels`. They get 15 ideas, each with a source link and three
hooks, and pick seven. They read seven short scripts on one page and approve them. The page
lists the four phone clips to record, with the exact task to give AURA. They record the clips
and drop them in the week's folder. The system then makes, for each reel:

```
social-media/weeks/2026-12-27/03-compare-speakers/out/
  reel.mp4     1080x1920, 15-30 s, voice and captions, no music
  cover.jpg    the first frame, with the hook on it
  sheet.jpg    one frame per second, for the personal-data check
  post.md      Instagram caption, Shorts title and description, X post
```

They post one a day and add a trending track inside Instagram. The next Sunday they paste in
views and shares, and the new ideas start from the hooks that did best.

A `demo` reel looks like this:

```
+----------------------+
|  Nobody is touching  |  hook on frame 0, then captions in the same place
|  this phone.         |
|   +--------------+   |
|   | real AURA    |   |  the phone recording, one continuous clip
|   | recording    |   |
|   +--------------+   |
+----------------------+  ends on a 2 s card: AURA logo + one call to action
```

## Out of scope
- **Posting or scheduling for the user.** They post by hand, which is also the only way to add a
  trending track in Instagram.
- **AI-generated images, video or avatars.** The user does not want them.
- **Filming the user.** Not one of the two chosen layouts.
- **Driving or recording the phone automatically.** It is the user's daily phone. They record.
- **Paid research tools** such as ScrapeCreators. Free research was chosen.

## Where things live
`social-media/`, `voicegen/` and `.claude/` are git-ignored and exist only on this computer.
This spec, the `social` row in `CLAUDE.md` and `skills-lock.json` are the only tracked files, so
the commit for a finished step holds its tick in this spec (and `skills-lock.json` in step 2).

```
social-media/
  brand-profile.md  voice.md       (new) who AURA is for, and how it talks
  results.csv                      (new) one row per posted reel
  templates/build.mjs              (new) turns one reel.json into out/
  templates/build.test.mjs         (new)
  templates/assets/                (new) fonts, AURA logo
  weeks/<date>/ideas.md scripts.md (new)
  weeks/<date>/<nn-slug>/reel.json (new)
```

## Steps

- [x] **1. Reel file, voiceover and caption timing**

  **What changes:** `social-media/templates/build.mjs` (new) and `build.test.mjs` (new). Plain
  Node, no packages.

  **Logic:** `reel.json` is the only input that a person or Claude writes per reel:
  ```json
  { "id": "03-compare-speakers", "series": "everyday", "layout": "demo",
    "hook": "Nobody is touching this phone.", "accent": "Nobody",
    "script": "Nobody is touching this phone. I asked it to ...",
    "cta": "Free and open source. Link in bio.",
    "clip": { "file": "clip.mp4", "in": 2.0, "out": 48.0 },
    "post": { "instagram": "...", "shortsTitle": "...", "shortsDescription": "...", "x": "..." } }
  ```
  - `validate(reel)` stops with a one-line reason when a field is missing, `series` or `layout`
    is unknown, `script` does not start with `hook`, the optional `accent` is not a word of it, a `demo` has no `clip`, `shortsTitle` is
    over 100 characters, or `x` is over 280.
  - **Voice:** run `voicegen run` from
    `voicegen/voicegen/voicegen-mark2/.venv/Scripts/voicegen` with `--engine live --voice Puck
    --mood casual --accent us-general --verify transcribe --outputs wav,json,txt --out vo`.
    `GEMINI_API_KEY` is read from `D:/Projects/aura-live-mcp/.env` into that process only and
    is never printed. If `vo/final_script.txt` already matches `script`, the voice is reused.
  - **Voice fails:** voicegen exits 0 when all is well, 1 on an error and 2 when it finished with
    warnings (listed in `vo/metadata.json`), for example a take that did not match the script.
    Both 1 and 2 stop the build, and a voice with warnings is never reused. A run is killed after
    180 s, because voicegen hangs silently when the Gemini limit is reached. A killed run leaves
    no files, so that reel's voice starts over next time. Other reels keep their finished voices.
  - **Captions:** `captionGroups(words)` takes `word_timestamps` from `vo/captions.json` (each is
    `{word, start, end}`) and makes groups of at most 5 words. It breaks after `.`, `!`,
    `?` and commas, and splits a longer phrase evenly so no word stands alone. Only one group shows at a time, and it stays until the next one starts.
  - **Length:** 0.2 s lead-in + voice (`duration` in `vo/metadata.json`) + 2 s end card.
    Outside 15-30 s the build stops and says how many seconds to cut or add.

  **Done when:** `node --test social-media/templates/build.test.mjs` passes these tests. The voice
  tests run a small fake voicegen script with a short time limit, so they need no network:
  `rejects a script that does not start with the hook`, `rejects a demo without a clip`,
  `rejects an X post over 280 characters`, `groups at most five words and breaks at sentence
  ends`, `keeps every word in order`, `rejects a reel outside 15 to 30 seconds`,
  `stops when voicegen exits with warnings`, `does not reuse a voice with warnings`,
  `reuses the voice when the script is unchanged`, `kills voicegen at the time limit`.

- [ ] **2. Brand files and the hook skill**

  **What changes:** `social-media/brand-profile.md` (new), `social-media/voice.md` (new), and the
  `hook-writer` skill from `social-media-skills/skills`, which also adds its entry to the tracked
  `skills-lock.json`.

  **Logic:** `hook-writer` reads these two files before it writes anything. `brand-profile.md`
  covers what AURA is, the two audiences, true claims with their source, and claims we must not
  make. `voice.md` covers tone, banned words and sample lines. Both are drafted from the root
  `README.md` and the installed `genz-dev-hype-scripts` skill. `voice.md` lists
  banned words one per line under the heading `## Banned words`.

  **Done when:** the user has read and approved both files, and `hook-writer` returns three hooks
  for the idea "AURA finds free seats for a movie". With the hooks saved in
  `hooks.txt` and the banned words in lower case, this prints nothing (no `grep -i` with `-f`:
  Git Bash's grep crashes on it):
  ```
  sed -n '/^## Banned words/,/^## [^B]/p' voice.md | grep -v '^#' | grep . > banned.txt
  tr 'A-Z' 'a-z' < hooks.txt | grep -wFf banned.txt
  ```

- [ ] **3. The demo layout, proven with one reel**

  **What changes:** the `demo` layout and the render in `build.mjs`; `templates/assets/` (new),
  copied from `social-media/2026-11-05/reel/assets/` (`fonts/Geist.woff2`, `img/aura-logo.png`).

  **Logic:** HyperFrames fixes a video's length in the page itself, and its batch render cannot
  change it per row. So `build.mjs` writes a small HyperFrames project for each reel, with the
  length, caption times and file names already filled in.
  - Colours: ground `#E7E9EC`, text `#0B0C0F`, accent `#FF2B1C` on one word of the hook at most.
    Font Geist 600.
  - Text sits between y 290 and 520, clear of the buttons Instagram and Shorts draw at the
    top. The phone sits below it, 800 px wide, and runs off the bottom
    of the frame, so its text is readable. All text stays above y 1330,
    because the apps draw their own buttons and captions below that.
  - The hook is on screen at frame 0 and stays until the first sentence ends. Captions then use
    the same spot.
  - The only motion is a 0.15 s fade between captions and a fade to the end card. No sound
    effects and no music.
  - The clip is trimmed and sped up with ffmpeg to fill the time before the end card. If that
    needs less than 1x or more than 4x, the build stops and gives the clip length it needs.
    The optional `clip.hold` freezes the last frame for that many seconds, so the result can be read.
  - The voice is levelled to -14 LUFS with ffmpeg `loudnorm`.
  - Then `npx hyperframes@0.10.56 check --json`, the render, `cover.jpg`, `sheet.jpg` and
    `post.md`. A check error stops the build before the render.

  The test reel uses seconds 28.5 to 47.5 (BookMyShow: finding evening shows and free seats) of
  the existing `social-media/2026-11-05/reel/assets/src/demos.mp4`, so it needs no new phone
  recording. The clip is 19 s, so this reel can be at most 21 s long, plus any `hold`. A one-frame-per-second
  look found no name, number or address in that part, only the city and cinema names. The Amazon
  part is not used: it is too short and shows a postal code. The old recorder's pause button
  is in this clip, but low enough that the frame crops it out.

  **Done when:** `node social-media/templates/build.mjs <reel folder>` exits 0; `ffprobe` on
  `out/reel.mp4` shows 1080x1920, one audio stream and 15-30 s; `sheet.jpg` shows no personal
  details; and the user has watched the reel and approved the look.

- [ ] **4. The text layout, proven with one reel**

  **What changes:** the `text` layout in `build.mjs`, and an optional `visuals` list in
  `reel.json`: `[{ "sentence": 2, "src": "mcp-panel.png" }]`.

  **Logic:** the same colours, font, fades, end card and length rule as step 3. The captions are
  larger and centred. While a sentence that has a visual is spoken, its image shows below the
  text. Visuals are real screenshots or logos only. `validate` rejects a visual whose file is
  missing or whose sentence number does not exist.

  **Done when:** the new test `rejects a visual for a sentence that does not exist` passes along
  with the rest, one `text` reel passes the same build and `ffprobe` checks as step 3, and the
  user has approved the look.

- [ ] **5. The `/weekly-reels` skill**

  **What changes:** `.claude/skills/weekly-reels/SKILL.md` (new) and `social-media/results.csv`
  (new) with the columns `date,id,series,layout,hook,platform,views,shares`.

  **Logic:** the skill runs these parts in order and stops where the user decides:
  1. **Results.** Ask for last week's views and shares and add them to `results.csv`. Rank hooks
     by shares per view, only within the same platform. This ranking is how success is measured.
  2. **Research.** Web search, Hacker News, Reddit and GitHub for what Android and AI-agent users
     ask and complain about. Write 15 ideas to `ideas.md`, each a `## ` heading with one
     `Source: <link>` line, a series, a layout and three `Hook: ` lines from `hook-writer`.
     An idea without a working source is dropped. If a source can't be reached, `ideas.md` says
     so. **Stop: the user picks seven.**
  3. **Scripts.** This skill writes every script: `dev` ones by the rules of
     `genz-dev-hype-scripts`, `everyday` ones by `voice.md`. One idea per reel, 35-65 words,
     starting with the hook, and only claims listed in `brand-profile.md`. Write all
     seven to `scripts.md` with the recording list. **Stop: the user approves and records.**
  4. **Build.** Run `build.mjs` one reel at a time, since one render already uses several CPU
     cores. A failed reel is reported and the others carry on.
  5. **Check.** Look at every `sheet.jpg` for names, numbers, addresses, notifications and
     account details. A clip that shows any is recorded again. **Stop: the user reviews.**

  **Done when:** in a new session `/weekly-reels` appears in the skill list, and running it
  creates `weeks/<date>/ideas.md`, then stops and asks the user to pick. In that file
  `grep -c "^## "` prints 15, `grep -c "^Source: http"` prints 15 and `grep -c "^Hook: "` prints
  45.

- [ ] **6. The first real week**

  **What changes:** one folder under `social-media/weeks/` (new).

  **Logic:** run the whole skill with the user: four `demo` and three `text` reels, with both
  series in the mix. Fix what slows it down in the skill or in `build.mjs`, not by hand in one
  reel.

  **Done when:** seven `out/` folders each hold the four files, every `reel.mp4` passes the
  `ffprobe` check from step 3, and the user says all seven are good to post.

## Left out on purpose
- **HyperFrames batch render:** it can't give each reel its own length.
- **`reels-script` and `batch-content-plan` skills:** the first is built around AI video prompts,
  and both hand off to a posting service we don't use. `/weekly-reels` covers what we need.
- **Word-by-word highlighted captions:** more motion than the clean look the user asked for.
- **A blur tool for clips:** recording a clip again is simpler and can't miss a frame.
- **Reading view counts automatically:** needs account access on three platforms to save a
  minute of pasting a week.
