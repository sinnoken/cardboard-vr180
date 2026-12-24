# Data formats

Every file the app writes: settings files in the app's private directory, and the scene calibration file (sidecar) next to each video.
These formats are deployed on users' phones and NASes. Any change to field names, types, or defaults must stay compatible with old files.

Code sources: `model/Profiles.kt` (fields and defaults), `data/ProfileStore.kt` (file names, read/write rules),
`source/Sidecar.kt` and `source/FileSource.kt` (sidecar location and read/write).

## Common rules

### Location

- Settings files are in `filesDir/vr180/` (that is, `/data/data/com.example.vr180/files/vr180/`).
  The phone copy of each scene calibration is in `scenes/` under it. Both folders are created automatically when `ProfileStore` is created.
- `AndroidManifest.xml` sets `allowBackup="false"`: these files are not included in Android backup and are deleted on uninstall.
- For `*.vr180.json` next to videos, see [Scene calibration file](#scene-calibration-file).

### Writing

- Content is `JSONObject.toString(2)`: UTF-8, 2-space indent.
- Every file (top-level settings files and files under `scenes/`) is first written to `<file name>.tmp` in the same directory, flushed to storage (`fsync`) and then renamed to the final name,
  so a power loss mid-write does not corrupt the file. If writing or renaming fails (for example, the storage is full), the final file keeps its old content,
  the failure is logged and the save method returns `false`.
- Each write rewrites the whole file with only the fields listed in the tables below. Any other fields in the file disappear on the next write.
- `Float` fields are written with `toDouble()`, so values may carry floating-point tails (for example, `0.30000001192092896`).

### Reading

- If the file does not exist, or its content is not a valid JSON object: the whole file is treated as missing and all fields use defaults.
  Content that is not valid JSON is kept as `<file name>.corrupt` (replacing an earlier one), so the next save does not destroy it. The app never reads that file.
- Missing field: uses that field's default (see the tables below).
- Types: reads use Android `org.json`'s `optDouble`/`optBoolean`/`optString`.
  Numeric strings are converted to numbers, `"true"`/`"false"` (case-insensitive) are converted to booleans, and numbers read as strings are converted to text.
  If conversion fails, the default is used. For a JSON `null` value, number and boolean fields use the default, and string fields read as `"null"`.
- Enum values (`alignment`, `choice`, `sort`) must match the enum name exactly (case-sensitive); otherwise the default is used.
- Value ranges are not checked: any number in the file is used as is. Ranges are enforced only when adjusting in the app UI.
- Exception: if an element of the `profiles` array in `lenses.json` or the `folders` array in `folders.json` is not a JSON object,
  reading throws `JSONException`, and this exception is not caught.

## device.json

Calibration of the phone itself (`DeviceCalib`).

| Field | Type | Default | Meaning |
|---|---|---|---|
| `pxPerMm` | number | `0` | Screen pixels per millimeter. `≤ 0` means uncalibrated; the system-reported density `(xdpi + ydpi) / 2 / 25.4` is used instead |
| `yawDriftDegPerSec` | number | `0` | Yaw drift rate measured at rest (degrees/second), cancelled linearly during playback. `0` shows as "Drift not checked yet" in Settings |
| `predictionMs` | number | `25` | How far ahead to predict head orientation (milliseconds) |
| `fullRecenter` | boolean | `false` | Recenter mode: `false` horizontal only, `true` full orientation |

When written:

- "Save" in screen size calibration: changes only `pxPerMm`; the value is system density × slider factor (0.85–1.15).
- A completed gyro check with a valid result: changes only `yawDriftDegPerSec`.
- Releasing the motion prediction slider: changes only `predictionMs` (UI range 0–60).
- Switching recenter mode in the player's "Settings": changes only `fullRecenter`; takes effect immediately.

The player reads it once at playback start and does not reread it during playback (switching recenter mode in the player also updates the in-memory value).

## lenses.json

List of viewer (lens) profiles and the active profile.

```json
{
  "activeId": "preset-cardboard-v1",
  "profiles": [ { "id": "…", "name": "…", "interLensMm": 60.0, … } ]
}
```

| Field | Type | Default | Meaning |
|---|---|---|---|
| `activeId` | string | `"preset-cardboard-v1"` | id of the active profile; can be a preset id |
| `profiles` | array of object | `[]` | User profiles, format in the table below; presets are not included |

Read rules:

- Presets always use the in-code values and are listed first. Elements of `profiles` whose `id` starts with `preset-` are ignored.
- If `activeId` is missing, an empty string, or matches no id in the list: `preset-cardboard-v1` is used.
- Only profiles whose `id` does not start with `preset-` are written, so presets never appear in the file.

When written:

- "Use Cardboard defaults" in Settings, or selecting a profile or "Use Cardboard defaults" on the viewer profiles page: changes only `activeId`.
- "Delete" on the viewer profiles page: removes that profile (the active profile cannot be deleted).
- "Save" in VR lens calibration: if the active profile is a preset, adds a new entry with a new random UUID and the name "My viewer (based on <preset name>)";
  otherwise overwrites the entry with the same id. In both cases `activeId` is set to it.

### Lens profile (LensProfile)

All distances are in millimeters.

| Field | Type | Default on read | Range in VR calibration page | Meaning |
|---|---|---|---|---|
| `id` | string | A new random UUID on every read | — | Identifier. The `preset-` prefix is reserved for presets |
| `name` | string | `"未命名"` (fixed Chinese text, not localized) | — | Display name |
| `interLensMm` | number | `63` | 45–80 | Distance between lens centers ("Lens separation") |
| `screenToLensMm` | number | `40` | 20–70 | Screen-to-lens distance; sets the image scale |
| `lensHeightMm` | number | `31` | See below | Vertical position of the lens centers; meaning depends on `alignment` |
| `alignment` | string | `"BOTTOM"` | Cycles through all three | `"BOTTOM"`, `"CENTER"`, `"TOP"` |
| `k1` | number | `0.3` | −0.5–1.5 | Radial distortion coefficient |
| `k2` | number | `0.2` | −0.5–1.5 | Radial distortion coefficient |
| `halfFovDeg` | number | `50` | 30–75 | Per-eye half field of view (degrees); everything beyond is painted black |
| `offsetXMm` | number | `0` | −30–30 | Shifts both eyes' images left/right together; positive = right |
| `tiltDeg` | number | `0` | −10–10 | Angle of the line between lens centers relative to screen horizontal (degrees); positive = right eye higher |

- `lensHeightMm`: for `BOTTOM`, the distance from the lens center to the bottom edge of the screen; for `TOP`, to the top edge (the UI limits both to ≥ 0).
  For `CENTER`, the vertical offset from the screen center, positive = up (the UI limits it to −30–30).
- `k1` and `k2` follow the Cardboard definition, with radius in tan-angle units. For the formula, see [architecture.md](architecture.md#rendering-pipeline).
- A profile with no `id` gets a different id on every read, so `activeId` cannot match it; if it is active, the app falls back to Cardboard defaults.
- The defaults on read are fallbacks for missing fields and differ from every preset.

### Presets

Defined in `LensProfile.presets()` and not saved. `offsetXMm` and `tiltDeg` are both `0`.

| `id` | `name` | `interLensMm` | `screenToLensMm` | `lensHeightMm` | `alignment` | `k1` | `k2` | `halfFovDeg` |
|---|---|---|---|---|---|---|---|---|
| `preset-cardboard-v1` | Cardboard defaults | 60 | 42 | 31 | `BOTTOM` | 0.441 | 0.156 | 40 |
| `preset-cardboard-v2` | Cardboard v2 (approx.) | 63.9 | 39.3 | 31 | `BOTTOM` | 0.34 | 0.55 | 50 |
| `preset-generic-center` | Generic (screen-centered) | 63 | 40 | 0 | `CENTER` | 0.30 | 0.20 | 50 |

## connections.json

Saved NAS connections (`SmbProfile`), in the order shown on the home screen.

```json
{ "profiles": [ { "id": "…", "name": "Living room", "host": "192.168.1.20", "share": "video", "user": "me", "password": "…", "domain": "", "bookmarks": ["Trips/2026"] } ] }
```

| Field | Type | Default | Meaning |
|---|---|---|---|
| `profiles` | array of object | `[]` | Connections, in the order added |
| `profiles[].id` | string | — | Unique ID (random UUID). Entries without an ID are skipped |
| `profiles[].name` | string | `""` | Display name; blank shows `\\host\share` |
| `profiles[].host` | string | `""` | Host IP or name ("Search local network" fills in the IPv4 address) |
| `profiles[].share` | string | `""` | Share name |
| `profiles[].user` | string | `""` | User name; blank (including whitespace only) logs in as guest |
| `profiles[].password` | string | `""` | Password, in **plain text** |
| `profiles[].domain` | string | `""` | Domain. There is no input field; a value written into the file by hand is kept on save |
| `profiles[].bookmarks` | array of string | `[]` | Home shortcuts for this connection, stored as share-relative folder paths with `/` separators |

- Written when a connection is saved or deleted or a bookmark is added or removed. Connecting does not write the file.
- `host`, `share` and `name` are trimmed on save; `user` and `password` are stored as is.
- A missing or corrupt file reads as an empty list.

## folders.json

Local folders the user has granted access to.

```json
{ "folders": [ { "uri": "content://…/tree/…", "name": "Movies" } ] }
```

| Field | Type | Default | Meaning |
|---|---|---|---|
| `folders` | array of object | `[]` | In the order added |
| `folders[].uri` | string | `""` | SAF tree URI (the string of the `OpenDocumentTree` result) |
| `folders[].name` | string | `""` | Display name, read from the document provider when added; if unavailable, the last URI segment or "Local folder" |

- Adding takes a persistable permission (read/write first, falling back to read-only). Adding the same `uri` again moves it to the end of the list.
- "Remove" releases the persistable permission and deletes it from the list.
- The file stores only the URI; the system keeps the permission itself. If the permission is revoked, browsing shows an error; remove the folder and add it again.

## controller.json

Controller button layout choice (`ControllerChoice`).

| Field | Type | Default | Meaning |
|---|---|---|---|
| `choice` | string | `"AUTO"` | `"AUTO"`, `"STANDARD"`, `"ONE_HAND"`; other values are treated as `"AUTO"` |

Written when switched on the controller test page. For how `AUTO` decides and the button mapping of each layout, see [the README's "Controls"](../README.md#controls).

## browse.json

Video list display options. `sort`, `descending` and `hideSmall` are shared by NAS and local folders; "Include subfolders" is remembered per folder.

| Field | Type | Default | Meaning |
|---|---|---|---|
| `sort` | string | `"NAME"` | `"NAME"`, `"DATE"`, `"SIZE"`; other values are treated as `"NAME"` |
| `descending` | boolean | `false` for `NAME`, `true` for `DATE` and `SIZE` | Whether to sort in reverse; when missing, the default direction for `sort` is used |
| `hideSmall` | boolean | `true` | Whether to hide videos under 50 MB |
| `typeFilter` | string | `"ALL"` | `"ALL"`, `"VR"` (VR180), `"FLAT"` (2D theater, plus videos set to 3D theater by hand); other values are treated as `"ALL"`. Videos whose type is not known pass every filter |
| `flatFolders` | array of string | `[]` | Folders with "Include subfolders" turned on, most recently turned on first, at most 200. Each key is the folder's URI: `smb://host/share/path` for NAS, the SAF document URI for local folders |

Changing any option writes all fields.
For option behavior, see [the README's "Video list"](../README.md#video-list).

## video_types.json

Each video's type, for the badges and the type filter in the video list. The real hand-set type lives in the scene calibration (`layout`); this file keeps a copy so the list does not read every video's calibration file from the NAS.

| Field | Type | Meaning |
|---|---|---|
| `items` | array | Most recently written first, at most 200 entries |
| `items[].key` | string | SHA-1 (lowercase hex) of the video key, same key rules as [scenes/](#scenes) |
| `items[].layout` | string | `"VR180"`, `"FLAT"` or `"FLAT_SBS"`; entries with other values are ignored |
| `items[].manual` | boolean | `true`: copy of a type set by hand; `false`: what Auto decided the last time the video was played |

- When a video plays, once its scene calibration is read the entry is synced to it: a hand-set type is written with `manual: true` (also for types set before this file existed or on another phone);
  with type Auto a `manual: true` entry is deleted and, once the metadata is read, the detected type is written with `manual: false`.
- When setting a type from the list fails because the folder is read-only and already has a calibration file, the entry follows that file's type, since that is what playback uses.
- Whenever the scene calibration is saved (VR "Save", VR "Video type", long-press in the list), a hand-set type is written with `manual: true`;
  saving with `"AUTO"` deletes a `manual: true` entry.
- A type set by hand on another phone (in the calibration file next to the video) shows as hand-set here only after the video has been played on this phone.

## positions.json

Last playback position of each video (for resume).

| Field | Type | Meaning |
|---|---|---|
| `items` | array | Most recently played first, at most 200 entries |
| `items[].key` | string | SHA-1 (lowercase hex) of the video key. Key rules are the same as [scenes/](#scenes); all variants of a video share it |
| `items[].posMs` | number | Playback position (milliseconds) |
| `items[].durMs` | number | Duration (milliseconds), `-1` when unknown |

When written: before switching to the previous/next video, when the player goes to the background or closes, and at the end. Not written before the user has started playback. After an error, the position where playback failed is written.
When the position is not worth resuming (`worthResuming` in `player/PlayerMath.kt`; thresholds users see are in [the README's "Controls"](../README.md#controls)),
the video's record is deleted instead of written. A missing or malformed file is treated as having no records.

## scenes/

Phone copies of each video's scene calibration. The content format is exactly the same as the [Scene calibration file](#scene-calibration-file).

- File name is `<SHA-1>.json`: the key encoded as UTF-8 and hashed with SHA-1, written as 40 lowercase hex characters.
- Key (`SidecarRef.key`):
  - NAS: the SMB URI string of the scene calibration file, for example `smb://nas/video/trip/trip.vr180.json`.
    The URI is built by `Uri.Builder`, and the path is percent-encoded. The host is the string entered in the connection settings,
    so connecting to the same NAS by IP and by name gives different keys.
  - Local folder: `local:<tree URI>|<documentId of the containing folder>|<video base name>.vr180.json`.
  - When the player receives no scene calibration file location (the current browse screen always provides one), the playback URI of the highest-resolution variant is used instead.
- Written every time "Save" is pressed in VR; never deleted automatically.

## Scene calibration file

A video's scene calibration (`SceneCalib`), stored in the video's folder and shared by all resolution variants.

### Location and file name

`<base name>.vr180.json`. The base name is the video file name without the extension and without the resolution tag.
For example, `trip_8K.mp4`, `trip_4K.mp4`, and `trip.mp4` all map to `trip.vr180.json`.
For resolution tag rules, see [the README's "File conventions"](../README.md#file-conventions).

### Fields

| Field | Type | Default | Step in VR calibration page | Meaning |
|---|---|---|---|---|
| `version` | number | — | — | Always written as `1`; ignored on read |
| `yawDeg` | number | `0` | 1 | Horizontal direction of the video's straight-ahead (degrees) |
| `pitchDeg` | number | `0` | 0.5 | Camera pitch when shooting (degrees) |
| `rollDeg` | number | `0` | 0.2 | Horizon tilt (degrees) |
| `eyeVerticalDeg` | number | `0` | 0.05 | Vertical offset between left and right eyes (degrees), split half per eye |
| `convergenceDeg` | number | `0` | 0.1 | Horizontal shift between left and right eyes (degrees), split half per eye |
| `swapEyes` | boolean | `false` | — | When `true`, the left eye samples the right half and the right eye the left half |
| `layout` | string | `"AUTO"` | — | Video type set by hand: `"AUTO"` (detected automatically, rules in the README's "Video type and theater mode"), `"VR180"`, `"FLAT"` (2D theater), `"FLAT_SBS"` (side-by-side 3D theater). Missing or unknown values read as `"AUTO"` |

- Angle fields wrap around to −180–180 when adjusted in the VR calibration page. "Set forward" computes `yawDeg` and `pitchDeg` directly.
- For how angles are applied to the image, see [architecture.md](architecture.md#rendering-pipeline).

### Read order

Read in the background at playback start. The first one that succeeds is used:

1. The scene calibration file next to the video: exists, is readable, and is a valid JSON object.
2. The phone copy in `scenes/`.
3. All defaults.

A scene calibration file that is not valid JSON is treated as not existing. If reading it fails (network, permission), playback uses the phone copy
and the player remembers that it has not seen the file: Retry and every edit read it again first, and as long as that fails, saves go to the phone only.
The file next to the video takes priority: even if the phone copy is newer (for example, the folder later became read-only), the one next to the video is used.

### Writing

When "Save" is pressed in VR "Video calibration", when "Video type" is changed in VR settings, or when a video type is chosen by long-pressing a video in the list,
these run in the background in order (changing the video type first reads the current calibration as described above and changes only `layout`):

1. Write the phone copy in `scenes/` (always written).
2. Write the scene calibration file next to the video (skipped when it could not be read, see [Read order](#read-order)):
   - NAS: open with `FILE_OVERWRITE_IF`; overwrite if it exists, create it if not.
   - Local folder: overwrite the file with the same display name in the containing folder (`"wt"` mode); if none is found, create a new file with MIME type
     `application/json`.
3. The result is shown in the menu status line: on success, "Video calibration saved on the phone and in the video folder"; if step 2 fails (read-only share,
   no write permission, network) or was skipped, "Couldn't save to the video folder; calibration saved on the phone only". If step 1 failed as well, the message says nothing was saved.

Setting the video type by long-pressing a video in the list is stricter, because nothing asks the user to confirm a save (`SceneRepository.setLayout`):

- If reading the scene calibration file next to the video fails (an error, not "file does not exist"), nothing is written, and a toast says the type was not changed.
- If the file next to the video exists but cannot be written, the phone copy is still written, but the toast says the type cannot be changed:
  the file next to the video is read first, so the phone copy would never take effect.
- Otherwise the result is shown in a toast ("Video type set to …", or "… saved on this phone only" when there is no file next to the video and it cannot be created).
