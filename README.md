# Create Space Program — KSP-style planets for Create Aeronautics

Explore round worlds, build ships with Create Aeronautics, and plan orbital maneuvers
and transfers. Create Space Program 0.1.0 uses **Minecraft Java 1.21.1**, **NeoForge 21.1.267**
and **Java 21**. These versions match the December 11, 2026 development setup.

Use `/csp` or `/csp help` for the command menu. The previous `/spacemod`
prefix remains available for existing commands and scripts. The NeoForge mod ID,
resource namespace and saved data still use `spacemod` for world compatibility.

## Installation

Put Create Space Program and these five NeoForge mods in the `mods/` directory on **both the
client and server**. Use matching versions on both sides.
When upgrading, replace the old `spacemod-*.jar` with the new
`create-space-program-*.jar`. Keep only one copy installed.

| Required mod | Tested version | Purpose |
|---|---|---|
| Create | 6.0.10 | Machinery and crafting |
| Create Aeronautics | 1.3.3 | Ships and moving contraptions |
| Sable | 2.0.6 | Physics |
| Dimensional Sable | 1.1.0 | Ship transfers between dimensions |
| Curios API | 9.6.1+1.21.1 | Body, back and feet slots for space gear |

The development build resolves Ponder 1.0.82, Flywheel 1.0.6 and Registrate
MC1.21-1.3.0+67 alongside Create. The dependency stack also loads Sable Companion 1.6.0,
Veil 4.3.2, Create Simulated 1.3.3 and Create Offroad 1.3.3. Avoid duplicate copies of
bundled libraries. JEI 19.76.1.484 and its library MezzConfig 0.7.1 are optional.
Development runs include both.

**Sodium on NeoForge 1.21.1** — With Sable 2.0.6 and its bundled Veil 4.3.2, use
[Sodium 0.8.13](https://modrinth.com/mod/sodium/version/uMOpc5uV). Sodium 0.8.15
requires Veil 4.5.3 or newer. When Sodium is present, it handles terrain sections
and weighted block models. CSP keeps its sky and weather hooks. Sodium's terrain
shaders do not use CSP's vanilla terrain transform, so check the appearance of
planet corners and terrain curvature before switching a world to Sodium.

See [mod metadata](src/main/templates/META-INF/neoforge.mods.toml) for version ranges,
[gradle.properties](gradle.properties) for pinned versions and [build.gradle](build.gradle)
for how the libraries are loaded.

## Build and run on Windows

Install JDK 21 and confirm that `libs/dimensional_sable-1.1.0.jar` exists. Gradle
reads that file directly and downloads the remaining dependencies on the first run.
Run each command separately in PowerShell from the project root.

```powershell
.\gradlew.bat build
.\gradlew.bat runGameTestServer
.\gradlew.bat runClient
```

The build produces `build/libs/create-space-program-0.1.0.jar`. Use the file matching
`mod_version` if older builds remain. The GameTest server exits after the suite.
Close the development client before starting GameTests because both use `run/`.
The dedicated development server uses `run-server/`.
Standalone Gradle launches of `runClient` and `runClient2` use separate build
outputs under `.gradle/spacemod-runClient` and `.gradle/spacemod-runClient2`.
This lets the game load classes on demand during a separate `build`. Restart
the client to test source changes. IDE launches and combined Gradle tasks
still use the normal output directory.

## In-game checks

Use a disposable round Overworld with cheats enabled. Wait for each test to finish.
Use `/csp help` for the command list.

| Command | What to check |
|---|---|
| `/csp planet where` | Confirm your position before moving. |
| `/csp test sky` | Check sky rendering and missing or remapped chunks at face changes. |
| `/csp test clouds` | Check weather density and rendering. Look along the corner from both sides to check the join in the near and distant clouds. |
| `/csp test handoff` | Launch a test rocket, check the climb into space and return, then inspect rider positions and client drift. Use `/csp test stop` to release the ship. |
| `/csp test corners 0` | Tour one corner from three faces. Omit the number for all eight. The tour teleports you, takes screenshots and finishes in Creative mode. |
| `/csp test chunks` | Check server loading at local orbital speed, 300 m up. |
| `/csp test chunks 80 100` | After sustained fast travel, fly the test bot at 80 m/s, 100 m above sea level. Check nearby holes after the three-second warmup and compare the unload queue with a fresh run. |
| `/csp test chunks 150 300` | Repeat at 150 m/s. The route must fit five seconds of flight on one face. Reduce speed or face diagonally across the centre if the route is too short. |
| `/csp test gear` | Check equipment detection in Curios and armor slots. |
| `/csp test autoburn` | Exercise the automatic 6 m/s maneuver. |
| `/csp test mappath` | Check predicted orbit paths across spheres of influence. |
| `/csp test chain` | Check chained transfers to the outer moons and the Pluto return route. |

Map path and chain tests run in the background. Wait for the final chat result
before starting the other test. Both share a pool capped at eight workers.
The command returns as soon as the test starts. Look for `[mappath]` and
`[chain]` in the server log for the actual results. When a route enters a planet's
sphere of influence and then a moon's, the map places the moon relative to the
planet's displayed position so the incoming paths meet.

The chunk test checks a six-chunk radius around a simulated player after a three-second
warmup. Passing requires zero nearby holes after warmup and an average server tick of
at most 50 ms. Check client coverage separately while flying by looking for
`[chunks] client` in `run/logs/latest.log`. Tour images go to `run/screenshots/cornertour/`.

## How planets work
Each planet is three pieces:
- `data/spacemod/dimension_type/<planet>.json` + `dimension/<planet>.json`: the world itself
  (every planet and moon is now a round cube-sphere world with its own terrain; see
  "Solar system and spaceflight" below).
- `data/spacemod/dimension_physics/<planet>.json`: **Sable** gravity/air for ships.
  Overworld default is `-11` m/s²; Moon uses `-1.8` with `base_pressure: 0` (vacuum,
  so balloons/propellers shouldn't lift).
- `PlanetGravity.java`: scales the vanilla gravity attribute for players/mobs to match
  (Sable only affects physics structures).

Sable docs: https://github.com/ryanhcode/sable/wiki/Dimension-Physics-Data

## Round Overworld (cube sphere)
The Overworld is a **cube sphere**: six square faces inflated onto a ball.

**New worlds start at 4,096 blocks around** (radius about 652 blocks).
New dedicated servers use `level-type=spacemod:planet_4096` when no level type
is specified. Existing saves and explicit server settings keep their sizes.
On the Create World screen's *World* tab, the
**Planet size** button (or *World Type*) offers
`Planet: 4,096 around` (radius ~650), `8,192` (~1,300), `16,384` (~2,600, same as *Default*)
and `32,768` (~5,200). The size is stored with the world (its terrain settings), read back
when the world starts and sent to players. Other world types (Superflat, Amplified...) give a
flat, vanilla Overworld. The examples below use 16,384 (faces 4096 x 4096); for other
sizes scale every number by size / 16,384. In the X/Z plane (north = -Z):

```
              +-------+
              |   N   |   north cap: X -2048..2048, Z -6144..-2048 (north pole at 0,-4096)
   +----------+-------+-------+----------+
   |    E3    |  E0   |  E1   |    E2    |   band: Z -2048..2048, wraps east-west at X = +-8192
   +----------+-------+-------+----------+
              |   S   |   south cap: X -2048..2048, Z 2048..6144 (south pole at 0,4096)
              +-------+
```

- **East-west band is seamless:** walk east forever, no teleport, no reload.
- **Poles are real places:** each cap is normal land with the pole point in the middle.
  E0 (longitude 0) joins both caps directly.
- **Every edge is seamless, including the turned ones.** E1, E2 and E3 meet the caps along
  edges turned 90/180/270 degrees. Each player gets those chunks rotated into their own frame,
  so they walk straight across without a teleport.
- **The 8 cube corners** (where 3 faces meet; lat +-35.26, lon +-45/+-135) have normal terrain and
  are fully walkable. Three faces give 270 degrees around a corner, but a block grid needs 360,
  so one 90-degree wedge directly *behind* the corner (as seen from you) shows a second view of
  real land: the faces continued across the edge nearest you. Every block has exactly one real
  copy, and mining or placing through any view changes that block. See "Corners" below.
- **Terrain is sampled from the real sphere** (`worldgen/SphereNoise`), so land, caves, ores
  and biomes continue across every edge and corner, over the poles and around the seam. Poles
  are icy.
- **Lat/long:** F3 screen, compass HUD, `/planet info`, `/planet where` (shows the face),
  `/planet tp <lat> <lon>`.
- **Maps** (keys rebindable under Controls > Create Space Program):
  - **Minimap** (top right; **N** toggles, **B** zooms 1/2/4/8/16 blocks per pixel): true north
    is always up, the arrow shows which way you face. Beyond your loaded chunks it shows what you
    have explored. Hidden while F3 is open.
  - **World map** (**M**): one seamless north-up map of the real planet, no cube faces. Zoomed in
    it is a local map; zoom out and it becomes a globe (lat/long lines every 15 degrees, equator
    highlighted). Drag to move or spin the globe, scroll to zoom, C to centre on yourself;
    lat/long under the cursor. Unexplored land is dark.
  - **Debug lines** (**,**): cube face edges on both maps and the corner seam (red) on the
    minimap, for testing.
  - **Exploration is remembered** in real planet coordinates as PNG tiles under
    `.minecraft/spacemod_maps/<world>/<dimension>/`. Every 30 seconds, the client
    queues changed tiles, copying at most one image per tick. A background worker
    encodes and writes those snapshots. Closing the map store waits for the active
    write and saves any remaining edits before releasing the images.
  - Round planets, including the Moon, support the world map. Flat dimensions get the live minimap only.
- **F3 on a round planet:** your real position and true heading are at the top; the client
  X/Y/Z, block, chunk and facing lines are moved to the bottom ("Client view"), since they are
  only your own flat layout and change when you cross seams and turned edges.

**Use a new world** after terrain changes.

### How the seam works (`seam/`, `mixin/`, `planet/Chart.java`)
- **The server stays canonical.** Every real block lives at one server position on one face.
  The unused parts of the X/Z plane hold inert filler chunks: nothing ticks there, nothing
  spawns there, and they are never sent to players.
- **Each player has a chart** (`Chart`): a home face plus a rigid map (rotation + translation)
  from real to client coordinates. The client sees one ordinary flat grid. Every chunk position
  in it resolves to a real chunk by crossing at most 2 edges (`Chart.resolve`), and that chunk
  is sent rotated (`ChunkRotation`: sections, block states, block entities, biomes, light,
  heightmaps).
- **Crossing an edge** moves the player's server position silently onto the other face
  (`Seam.transfer`) and updates the chart, so the client never notices. The home face only
  switches 4 blocks past an edge (hysteresis), so walking along an edge does not flicker.
- **Packets are rewritten per player** (`PacketFolding`):
  - Block updates go to every copy the player can see.
  - Entities, sounds and particles go to one copy: the one with the fewest crossings, then the
    nearest.
  - Directions, yaws and velocities are rotated.
  - Positions the client sends (movement, mining, placing, using, signs) are mapped back to the
    real block.
- **Server-side alias** (`Alias`, `LevelMixin`, `BlockCollisionsMixin`): reading, writing or
  colliding with a block in the unused area just past an edge hits the real block over the
  edge, turned. Mobs and items that wander over a turned edge are moved onto the real face,
  with their velocity rotated (`PlanetWrapHandler`).
- **Chunk loading:** each player holds `spacemod_chart` tickets on the real chunks behind their
  rotated and remapped views, so everything visible across an edge or corner is loaded and
  ticking.
- Only positions with |Z| < 1,000,000 are touched, so Sable's ship plot grid (~20M blocks out)
  is never affected.
- Terrain: `data/minecraft/worldgen/noise_settings/overworld.json` + `worldgen/` (needs the
  access transformer in `META-INF/accesstransformer.cfg`). Circumference lives in that JSON
  **and** `planet/Planets.java`.

### Corners
A cube corner joins three 90-degree face corners: 270 degrees in total. A Minecraft client has
one flat grid with 360 degrees around every point. That is geometry, not a bug: every
square-grid sphere has 8 such points.

**Seamless corners (default, `client/corner/*`, `planet/CornerFan`):** the three faces are drawn
as one continuous fan. There is no fourth quadrant, no duplicated land and no cut.
- **Mapping:** around the corner every point has a real angle (0-270 degrees, on the actual cube
  surface) and a distance from the corner. A sector of half-angle `protectedAngle` (default 50
  degrees) around your own direction is drawn exactly as the client world. The rest, behind the
  corner, is stretched sideways to fill 360 degrees, smoothly (smoothstep), and the two edges of
  the empty client quadrant are drawn as the one real edge they are. Distance from the corner is
  never changed. The stretched sector follows you as you walk around the corner.
- **Distortion (unavoidable):** going once round a corner turns everything by 90 degrees, so a
  continuous drawing cannot be exact outside some small region; the stretch has to reach the
  horizon somewhere. Here it is behind the corner: blocks there are up to 2.1x wider sideways at
  the default setting (1.9x at 30 degrees, 2.5x at 75), and straight lines bend into arcs. Radial
  distances are exact.
- **How:** vanilla's world vertex shaders (terrain, entities, block entities, block outline,
  particles) are patched as they compile (also when Veil recompiles them) to turn each vertex
  around the corner, and to drop the client's duplicate quadrant. Only plain world draws are
  bent (GUI, held items and anything with its own transform are not). Culling tests where things
  are drawn. Near a corner the section graph skips the interior of the hidden duplicate
  quadrant and stops at sealed exits. It keeps sideways paths, the seam edges, the
  camera neighborhood and uncompiled sections open. The client world, collision and the server
  are unchanged.
- **Picking:** the crosshair ray is followed through the bend, so you target the block or mob
  you see (only differs within about 6 blocks of a corner).
- **Collision** happens in the client world. You always stand in the exact sector, so it matches
  what you see, except within about 0.7 blocks of the corner point itself.
- **No flicker at the corner point:** the client predicts the server's view from its own
  latest position (the received one lags a tick or two, which briefly put you "in" the
  face-less quadrant and switched the fan off), the server sends the view as soon as it
  changes, and vanilla's list of visible sections is refreshed when the fan moves (otherwise
  a whole quadrant could stay missing for about half a second).
- **Draws with their own transform** (Sable ships drawn through their pose, batches drawn in
  view space) are bent too: the shader gets `SmModel` = view⁻¹ × model-view and bends the
  vertex in camera-relative world space. Only draws inside `renderLevel` are bent (never the
  held item or GUI).
- **Flywheel** (Create's shafts, cogs, belts, contraption and ship parts): Flywheel's shared
  vertex step (`flywheel:internal/common.vert`) is patched as Flywheel reads it, and the fan is
  uploaded whenever Flywheel binds a program (`FlywheelShaderPatch`, `FlywheelSourceMixin`,
  `FlywheelProgramMixin`).
- **Clouds** are bent too (drawn scaled 12 × 1 × 12, so through `SmModel`).
- **Ships** are placed in the same copy of the land as the chunks under them (the view's
  primary cell), not the copy nearest the player, which near a corner could be the hidden one.
- **Settings:** `config/spacemod-client.toml`: `seamless` (off = the older view below) and
  `protectedAngle`.

**Older view (`seamless = false`):** the quarter directly behind the corner shows real land a
second time, the half nearer each neighbouring face continuing that face, cut along the line
from you through the corner (seen end-on). It turns with you in 7.5-degree steps.

- **Walking through the corner** works from any direction: diagonally, along an edge, back and
  forth, or circling it. Your real position always lands on a real face. Speed, heading and
  camera stay continuous, and the decision is deterministic, including exactly on an edge or
  the corner point.
- **Blocks:** mining or placing changes the one real block, and every place it is drawn updates.
- **Tour test:** `/csp test corners [0-7]` (singleplayer, cheats) visits each corner from all
  three faces: looks around 360 degrees at 6.5 and 2 blocks, looks down from above (also with the
  fan off, for comparison) and walks in from 30 blocks through the corner into both other faces.
  Screenshots go to `screenshots/cornertour/`; `[corner tour]` log lines report real-position
  jumps and whether anything moved on screen when the view changed.

### Decoration and surface across turned edges
- **Trees, boulders, structures and their mobs** cross turned edges (`worldgen/EdgeDecoration`).
  Whatever decoration writes into the unused filler chunk past an edge is recorded, mapped to
  the real block it previews (same rule as the terrain), turned, and placed in the real chunk:
  during that chunk's own decoration, or as soon as it is loaded if it is already finished.
  Pending items are saved with the world (`data/spacemod_pending_worldgen.dat`). A carried block
  only replaces what the decoration saw, air, or plants/snow, never water, other trees or
  anything built. Filler chunks grow no features of their own and start no structures. No
  chunk-generation scheduling is changed. The log prints an `[edge decoration]` summary once a
  minute while anything happens.
- **Surface patches, ice and snow, flower/grass patches** (`worldgen/SphereSurface`): vanilla's
  flat 2D noises for surface rules (gravel, coarse dirt, stone, badlands bands and pillars,
  icebergs, surface depth), frozen-ocean freezing, the mountain snow line, and patch density are
  sampled at the block's real 3D point on the sphere, so their patterns carry across every edge.
  Biome temperature and patch density have no level to ask, so they switch on position alone;
  their pattern also changes (harmlessly) in other dimensions. The client's rain/snow rendering
  uses its own coordinates, so the rain/snow border you see may be slightly off near edges.

### Testing
- `gradlew runGameTestServer` runs the in-game corner suite
  (`src/main/java/com/spacemod/test/CornerGameTests.java`). It covers all 8 corners from each of
  the 3 faces:
  - block identity: write and break through edges, rotation, symmetry
  - collisions
  - fake players walking diagonal, along-edge, zigzag and circle paths
  - views mapped back to real blocks
  - rotated chunk contents
  - mobs and items crossing edges
  - east-west lap and pole regressions
  - terrain agreement: the real overworld generator at all 24 face edges, two seeds, both sample
    offsets (density matches exactly past turned edges; height steps compared with inside a face)
  - surface patterns: surface-patch noise, patch density and frozen-ocean freezing across turned edges
  - game logic across every turned edge (separate `edge_logic` batch): water spreading and
    draining, redstone lamps and wire switching on and off, and a zombie finding a path over the
    edge (to the block over the edge, and to the same target given as its real position)
- The game-test world (`run/world`) is kept between runs. If a test that builds blocks
  misbehaves after you change its layout, move that folder away for a fresh world.
- Results are in `run/logs/latest.log`; search for `[corner tests]`.
- In a dev client you can also run `/test runall`.

### Known limitations
- **Corners are stretched behind them** (seamless view): up to 2.1x sideways, see Corners. With
  `seamless = false` there is instead a duplicated quarter and a cut behind each corner.
- **One spot per face corner is shared, for non-player logic.** The empty spot diagonally
  outside a face's corner block borders two different real corner blocks, one on each other face.
  Players are unaffected, because their chart knows which side they came from. Mobs, items and
  block updates use a fixed rule and always reach the same one of the two, so a mob squeezed
  exactly into a corner sees one of the two neighbours.
- **Mod packets** (`seam/ModPackets`): block positions, points (Vec3 / JOML vectors), facings
  and NBT block positions in any mod's own packets are converted both ways (to your view going
  out, back to real coming in), so Create's wrench panels, mechanical arm targets, linked
  controllers and similar actions hit the right block after an edge or the seam. Only values that
  are clearly nearby places are converted (in your view going out; within 96 blocks of you coming
  in); small vectors (offsets, directions) and ship plot coordinates are left alone, and facings
  turn with the packet's first converted position. Each packet type converted is logged once
  (`[spacemod seam] converting positions in mod packet ...`). Limits: positions stored in other
  shapes (separate x/y/z ints, packed longs, Maps) aren't recognised, and a relative offset that
  happens to look like a nearby world position (only possible near the world origin) would be
  converted by mistake.
- **Ships (Sable / Create Aeronautics)** (`compat/SableAdapter`, `planet/Frames`):
  - A ship is one rigid body, so it keeps **one frame** while it straddles an edge or the seam.
    Once its centre of mass is 0.5 blocks past, the server teleports it to its real place on
    the other side, turned with the edge (velocity turned too). Mobs riding it move with it;
    players follow through their own movement packets.
  - Every ship pose sent to a player (start tracking, movement over TCP or Sable's UDP, splits)
    is redrawn through that player's view, so ships cross smoothly on screen. Tracking range
    is measured on the player's screen, so ships across a seam or edge load.
  - Standing on a ship works: the player's view follows them while they ride.
  - Ship physics past a turned edge collides with the real land and builds across the edge
    (Sable's terrain reads are aliased, turned; edits there update the physics copy too).
  - If your view re-centres so a ship is drawn in a different copy (near corners), the server
    stops and restarts tracking it for you, so it appears in place instead of gliding.
  - Punching a ship uses the right direction across turned edges.
  - The Creative Physics Staff (Simulated, inside the Aeronautics jar) works across edges and
    seams: its drag goal, wanted orientation and clicked point are turned into the ship's frame,
    and the beam other players see is redrawn in their view.
  - Opening a block's screen (Create's schematic table, most machines) sends the block position
    in your view, so the client finds the block after you've crossed an edge or the seam.
  - Sable's admin gizmo (move tool) sends its target point in your view; it is turned into the
    ship's frame like the physics staff. (Code done; still to be checked in game.)
- **Game logic across turned edges** (`mixin/LevelMixin`, `mixin/ServerLevelMixin`,
  `mixin/PathNavigation*Mixin`, `mixin/GroundPathNavigationMixin`):
  - Water and redstone work across turned edges (tested at every edge). Block reads and writes
    there go to the real block, and ticks scheduled at a spot past the edge (a lamp turning off,
    water reacting to a change) run on the real block over the edge.
  - Mobs path across turned edges. Their pathfinding sees the real blocks over the edge (in
    loaded chunks). Targets on another face, or across the seam, are converted into the copy just
    over the edge from the mob. After a mob crosses, it drops its old path and plans again.
  - Mobs and other entities across turned edges and the seam (Nov 26):
    - Reach (breaking, placing, attacking) is also accepted when the target is within reach
      along the planet's surface (vanilla measures on the flat plane, where a block just over a
      turned edge belongs to another face, far away).
    - Knockback is turned into the target's face frame.
    - Despawning measures the distance to the nearest player along the planet. Before, a mob
      crossing an edge next to the player despawned at once (it vanished; spawn-egg mobs placed
      over an edge never appeared).
    - Real chunks seen across an edge are entity-ticking within the simulation distance (chart
      tickets at level 31), and an entity only crosses once the chunk it crosses into is loaded
      for entities (short ticket, waits a tick or two at the edge).
    - The server re-sends entities whose copy changes when the view changes, re-checks entity
      pairing after sending chunks, and places an entity by where it is (not vanilla's stale
      "last sent" position) when it is first sent.
    - Distances between entities on different faces (or across the seam) are measured in one
      frame on the server (Entity.distanceTo / distanceToSqr): mob targeting and follow range,
      creeper fuses, natural-spawn spacing and sound range work across edges. Mobs look at,
      melee (attack boxes) and skeletons aim at targets across an edge in their own frame.
      Confirmed in game (Nov 26).
    - Ranged mobs aim across edges too: crossbow users (pillagers, piglins), witches (leading a
      moving target), snow golems, drowned tridents, illusioners, llama spit, blaze and ghast
      fireballs (and blazes fly towards you).
    - Explosions hurt and push entities over an edge (CrossExplosion): the blast box past the
      face's edge is mapped onto the face the land really belongs to; damage, line of sight and
      push are vanilla's, worked out in the blast's frame and turned into the entity's.
    - The wither (movement, side heads, skulls), shulker bullets (steering, and a new heading
      after crossing an edge) and breeze wind charges also aim across edges.
    - Natural spawning and random ticks (crop growth, etc.) happen in chunks within 128 blocks
      of a player measured along the planet, so chunks just over an edge count as near.
  - Still not handled: pistons pushing across a turned edge, and the light engine (light can
    show a seam at turned edges).
- **Not every packet is rotated.** A few rarely used packets aren't rewritten, and some
  entity-metadata directions aren't rotated: `/fillbiome` refresh, vibration particles,
  structure and command block UIs, and painting/item-frame facing seen through a turned edge.
- **Terrain on slopes can step by 3+ blocks at turned edges about twice as often as inside a face**
  (roughly 1-1.5% of edge columns). Vanilla interpolates terrain on a 4-block grid; a turned chunk's
  grid can't line up with its neighbour's while also keeping every block in place. The raw terrain
  matches exactly; only the interpolation differs.
- **Old-style caves and ravines (carvers) cross every edge** (`worldgen/EdgeCarving`): carver
  starts in filler chunks are dropped, their seeds wrap at the seam, and carvers starting on the
  face across a turned edge are run in a turned scratch copy of the chunk and copied back.
  Confirmed in game (Nov 26).
- **Biome borders can jog by up to one 4-block biome cell at turned edges.** Vanilla samples
  biomes at a corner of each 4 x 4 cell, and a turn moves that corner.

## Orbital flight (milestone 1, Nov 26)

KSP-style orbits around a round planet, for Sable ships that carry a **Flight Computer**.

**Try it:** `/csp testship` (op) builds and assembles a small rocket in front of you
(an iron Thruster, gimballed, under a 3 x 3 iron deck, Create seat, Flight Computer; the drag,
auto burn, docking and hand-off tests build the same one). Sit in the seat:
R / F throttle up / down, Z full, X cut, W / S pitch, A / D yaw, Q / E roll, M orbit map.

**Flight Computer setup** — Right-click the computer with an empty hand. Enter a ship name
(up to 32 characters) and press Save to show it on the flight HUD and orbit map. Clear the
name to restore the default label. Settings are stored on the computer. If a ship has several
named computers, the first name in alphabetical order appears.

To drive a Create Redstone Link from the pilot seat, select a slot beside a control and click
an inventory item to copy its frequency without consuming it. Right-click a slot to clear it.
Both slots empty disables the output. Save, then put a nearby Redstone Link in receiver mode
with the same items in the same order. For example, assign iron ingot and redstone dust to
Yaw left to power a receiver while holding A. Use distinct pairs for independent outputs.
Pitch, yaw and roll each have two directions. Throttle mirrors the ship's throttle from 0 to 15,
including auto burns while piloting. Signals stop on dismount or input timeout. The links
work alongside normal steering. Hold W over the Flight Computer item for the Ponder walkthrough.
`/csp orbit` prints the orbit of the ship you're on; `/csp orbit circular <altitude>`
(op) puts it straight into a circular orbit, heading east.

**Units and scale.** 1 block = 1 m, 1 tick = 1/20 s; orbital time is the world's game time (it
stops while the server is off). The planet's radius is R = circumference / 2pi measured at sea
level (Y 63); surface gravity is Sable's ship gravity (11 m/s^2), so GM = 11 R^2. The planet
turns once per Minecraft day (1200 s). The atmosphere ends where Sable's air pressure does, at
the build limit (Y 320).

| world | R | circular speed 400 m up | period | escape speed (surface) |
|---|---|---|---|---|
| 4,096 | 652 m | 66.7 m/s | 99 s | 120 m/s |
| 16,384 | 2,608 m | 157.7 m/s | 120 s | 240 m/s |

**How it works** (`orbit/` is plain Java, `flight/` ties it to Sable):
- `PlanetFrame` converts a world state (a face's flat coordinates, Y, velocity) to the planet's
  inertial frame and back: direction from `CubeSphere.point`, distance R + (Y - 63), velocity
  through the map's derivatives (the flat grid is skewed by up to 30 degrees near corners), and the
  planet's spin. `Kepler` propagates two-body motion exactly (universal variables); `Orbit` gives
  apsides, countdowns, impact and the path.
- **Physics mode** (`FlightStep.step`, from `ServerSubLevel.prePhysicsTick`): before every Sable
  substep the ship's state is taken to the inertial frame, moved one substep under real gravity
  and taken back; the difference from what Sable would do (flat 11 m/s^2, drag above the
  atmosphere) is added to its velocity. Thrust and collisions work as usual on top. Sable moves
  bodies by their end-of-step velocity, so the ship is given the step's average velocity and the
  difference is subtracted again next substep ("bias"): the path is then exact, not first order.
  Above the atmosphere the attitude is held fixed in space (blended in over the top 100 m).
  The frame's axes at a point come from where small steps along world +X / +Z land on the
  sphere (through the same frame -> face map positions use), squared up by a 2D polar
  decomposition (the grid is sheared near corners). Note the flat world maps onto the sphere
  mirrored (+X, up, +Z land left-handed): the attitude is B M O M with M the mirror of Z, and
  the world turns at (-wx, -wy, wz) of the basis rate (`FlightStep.mirrorRate`). Where two
  faces' grids meet at an edge the grid lines crossing it kink (0 mid-edge, up to about 30
  degrees of frame turn next to a corner); that turn is queued and applied at no more than
  2 rad/s instead of in one substep.
- **Rails** (`FlightStep.rails`): coasting above Y 340 with the engines off for 1 s (one-body
  ships), the ship is steered onto its exact Kepler position every substep. Thrust, the
  atmosphere, or being knocked more than 2 m off its orbit returns it to physics mode.
- **Saving**: entering rails writes the orbit (state, epoch, attitude in space) into the ship's
  Sable user data. When the ship loads again it is moved along its orbit to the current time, or
  set down on the ground where its path met sea level if that happened in the meantime.
- **Parts**: the engine is the Thruster below (the one-block Rocket Engine was removed Dec 11;
  any left in a world disappear when it loads). `engineThrust` (server config) is one engine unit
  at full throttle, in Sable force units (one block weighs about 11). An iron Thruster gives 1.5
  units, or 2,250 force at the surface and 225 in vacuum with default settings. The Flight Computer has built-in reaction
  wheels (rate control; no input = hold rotation). Place it normally for a level nose, or while
  sneaking for a rocket (nose up, top towards where you faced).
- **Rocket Fuel** (Dec 11): Thrusters burn it from any Create Fluid Tank on the ship (any fluid tank
  block works; the fuel weighs nothing). Made in a Create Mixer (no heat): a coal or charcoal, a dried kelp and 250 mB of lava
  give 250 mB; it has a bucket. An iron Thruster gets `fuelImpulse` (1.125) impulse per mB, better
  bases more (Diamond x1/0.85, Brass x1/0.70, Netherite x1/0.55); at full surface thrust an iron
  Thruster burns 2,000 mB a second by default and 200 mB a second in vacuum. The
  HUD shows a FUEL bar in the right column (under the orbit / maneuver lines) with the delta-v left
  and the mB in the tanks (fuel x impulse per mB / mass), and the maneuver panel warns when a node needs more delta-v than is left. An
  empty tank stops the engines and their flame (even with the throttle still up). `/csp ship build`
  places a Create Creative Fluid Tank behind the seat and sets it to supply unlimited Rocket Fuel.
  Automated fuel tests still use a standard tank. `/csp ship fuel` (op) fills every tank on
  your ship. `fuelRequired = false` (server config) turns fuel off. `/csp test fuel` checks the
  fluid, bucket and recipe, the readouts, the amount burned and that an empty tank stops the engine.
- **Weather Radar dish** (Dec 11): a white curved dish (middle panel, side panels set forward, top and
  bottom lips) with a grey back, drawn like Create's own turning parts (a Flywheel `PartialModel` through
  Create's `CachedBuffers`, shaded by side): every face has explicit texture coordinates: the dish
  reaches 18.5 px, above the block, and faces without them get coordinates from their place in
  the block, negative above 16, which read neighbouring textures in the atlas: transparent ones made
  the top of the dish vanish under the cutout renderer, a dark one left a stray square. It turns by Create's
  animation clock, so it also turns in Ponder.
- **Ponder** (Dec 11): hold W over a Thruster Top or Base, the Flight Computer, a Reaction Wheel, a
  Rocket Fuel bucket or a Create Fluid Tank (making fuel in a Mixer, filling a tank), the Weather Radar
  (driving it, the scope, the comparator, warnings), the Low / High Pressurizer, or Gravity Boots. The
  Thruster and Flight Computer scenes show the fuel tank and the fuel display.
  Scenes: building a Thruster (base, top, firing, the gimbal swinging, the four tiers), flying with
  the Flight Computer (level vs sneaking placement, controls), turning with Reaction Wheels
  (`client/ponder/SpacePonderPlugin` + `SpacePonderScenes`, structures in `assets/spacemod/ponder/*.nbt`).
  The shown text comes from the lang file (`spacemod.ponder.<scene>.header` / `.text_N`, in the
  order the scene shows them), so change both together.
- **Reaction Wheel** (Dec 11): more turning. A ship's turning torque is the Flight Computer's own
  `computerTorque` (35, weak) plus `wheelTorque` (40) for each Reaction Wheel on it; its angular
  acceleration is that over its moment of inertia about the turn, at most `turnAcceleration` (1.5
  rad/s^2), so heavier ships need more wheels (the 3 x 3 test rocket, inertia 56 about its roll axis,
  turns at 0.63 alone and reaches the cap with one wheel; `test wheels` PASSED Dec 11: 0.68 and
  1.62 measured against 0.63 and 1.50). Holds brake in time with what the wheels give. No
  power needed; any side up. Recipe: a shaft, 2 iron sheets, a large cogwheel and an andesite casing
  (nothing from the Nether; a Flight Computer takes one). `/csp test wheels` rolls a plain test rocket and one with 2 wheels from rest and checks
  each turns at its expected rate.
- **Thruster** (Dec 2): a Thruster Top on a Thruster Base is one engine, nozzle down.
  **Gimbal (Dec 10):** whenever you steer (firing or not, as in KSP), the base's bell swings up to its tier limit (at 40°/s)
  to help the turn the Flight Computer asks for (your steering, or a hold), and the push leans with
  it, so a thruster below the centre of mass steers the ship too (`content/Gimbal`: the lean goes
  along wanted-turn x lever, so its torque always helps; a single thruster can't help roll about
  its own axis). The tilt is sent to clients and the bell is drawn swung about its top
  (`ThrusterBaseBlockEntity`, `client/flight/ThrusterBaseRenderer`); flame comes out of the bell's
  mouth. `test thruster` checks the gimbal's maths and shows the bell's tilt. The base's inventory
  icon is the usual block view again (it was the bell flat from the side: a black cone).
- **Thruster tiers** (Dec 10), set by the base (same bell, recoloured; `content/ThrusterTier`):

  | Tier | Base | Push | Gimbal | In space | Fuel use |
  |---|---|---|---|---|---|
  | 1 | Iron (`thruster_base`) | x1 (1.5 engine units) | ±4° | x1 | x1.00 |
  | 2 | Diamond | x1.5 | ±6° | x1.25 | x0.85 |
  | 3 | Brass | x2 | ±8° | x1.5 | x0.70 |
  | 4 | Netherite | x3 | ±10° | x2 | x0.55 |

  "In space" multiplies `spaceThrustScale` (0.1) for that engine (`Flight.thrustScale(level, y,
  spaceFactor)`, and each engine counts by its own strength in the ship's readouts). Fuel use
  compares the fuel needed for the same impulse. Recipes: Flight Computer (Dec 11) = 2 redstone repeaters, a compass, 2 redstone, a Reaction Wheel and an iron sheet; Thruster Top = 4 iron sheets,
  2 redstone, a blast furnace; Iron base = 4 iron sheets + an iron block; Diamond = 5 diamonds + an
  Iron base; Brass = 4 brass blocks + a precision mechanism + a Diamond base; Netherite = smithing a
  Brass base with a netherite upgrade template and a netherite ingot. `test thruster` checks each
  tier beats the one before in everything and that the iron base gives 1.5 engine units.
  The thrust axis the Flight Computer points includes the bell's steady lean (`Engine.push()`, the
  tilt averaged over about a second of firing), so the lean that keeps the push through the centre
  of mass doesn't leave the burn off sideways (Dec 11; holding the bell straight instead let the
  off-centre push tip the ship). `test docking` now orbits 100 m above the up hand-off when that is higher than
  500 m (700 m at the Overworld; at 500 m both ships were handed straight back down).
- **Readout and map**: the server sends the pilot and passengers the orbit 4 times a second; the
  client shows altitude, surface and orbital speed, Ap / Pe with countdowns, impact warning,
  throttle, and the orbit on the world map (M; originally a separate O map, since dropped).
- **Chunks in space**: above Y 400 (`spaceViewY`) players get `spaceViewDistance` (3) chunks so the
  server doesn't generate terrain under a ship at orbital speed.

**Tests** (`tools/orbit-tests/OrbitTest.java`, plain Java, last output in `last-run.txt`): circular,
elliptical, escape and impact orbits; world <-> inertial round trips on every face, edge and
corner; physics mode through an emulation of Sable's integrator (constant gravity, drag,
semi-implicit Euler, 4 substeps) and of `crossEdges`, for 3 orbits each (equatorial, polar,
inclined ellipse, through a corner): 0.00 m off the exact path, attitude drift 0.00 degrees
(measured from where the body's axes really land on the sphere, independent of the basis
convention);
rails; save/load after 3 h; a ship at rest has only the ground's speed; a full ascent, coast,
circularisation and physics -> rails switch with no jump. 62 checks pass at 4,096 and 16,384.

**Attitude fixes from the Nov 27 game logs.** Two bugs the imitation tests could not see,
because they measured attitude with the same (wrong) basis the code used:
- Past an edge turned 90/270 degrees (band <-> cap), before the ship is moved across, the axes
  came out 150-170 degrees off; the ship then swung that far (at 2 rad/s) after every such edge.
- In-face, the frame's turn was applied un-mirrored: right for east-west motion, but a ship
  moving north-south pitched the wrong way (twice the horizon's turn).
Both are fixed and the tests now measure true axes on the sphere; still to be confirmed in game.

**Seated players and chunk views (Nov 27, confirmed in game).** A passenger's client sends no
position (Sable only sends one now and then), so the server's idea of where a seated pilot is on
their screen lagged up to ~2 s and then jumped 6-8 chunks: half the view was dropped and re-sent
at once (black patches, 300-500 ms server ticks, camera jerk, ship/pilot desync).
`SableAdapter.followSeated` now follows seated players every server tick from where Sable puts
them; the view moves a row at a time (largest rebuild 38-58 chunks, worst tick under 90 ms).
`PilotTickets` keeps a manned ship's own chunks ticking (Sable would otherwise put it away under
its pilot, who is not counted as inside it). Diagnostics: `[ticks]`, `[view]`, `[frames]`, `[seat]`.

The early flight estimates above use a simulation of Sable's integrator. For an
in-game check, use the flight tests listed by `/csp test`.

**Altitude references (one rule everywhere).** Every threshold is a world Y of the ship's centre
(Sable's pose position), the same quantity Sable's air pressure uses:
- atmosphere top = build limit, Y 320 (257 m above sea level at Y 63);
- Sable's drag is cancelled above Y 320; attitude-in-space blends in from Y 220 to Y 320;
- rails need the centre above Y 340 and drop at or below it;
- the HUD and map show altitude above sea level (Y - 63); the map's atmosphere ring is Y 320.
Nothing is measured from the terrain.

**Unloaded-impact shortcut.** When a coasting ship that was unloaded loads again, its saved orbit
is checked against the sea-level sphere (radius R, Y 63). If the orbit reached that sphere in
the meantime, the ship is simply placed at that point, 3 blocks above the heightmap, stopped.
This is not terrain-aware landing and not a collision simulation: terrain above sea level, the
descent, the impact speed and any damage are all ignored. A loaded ship lands or crashes through
Sable's normal physics.

**Spacecraft registry and recovery.** `data/spacemod_spacecraft.dat` (overworld data) lists every
spacecraft: last position, status (loaded / unloaded), the chunk Sable holds it in, and its orbit
if it was coasting. Updated every second while loaded, when it goes on or off rails, and when
Sable unloads it (`HoldingChunkMapMixin` on `moveToUnloaded`). After a restart, ships that were
loaded count as unloaded under their last chunk.
- `/csp ships`: the list.
- `/csp ship locate <id>`: for an unloaded coasting ship, where its orbit has taken it now
  (or where it met sea level).
- `/csp ship recover <id>` (op): short-lived tickets (30 s, radius 2) on the chunk(s) Sable
  holds it in wake it, and it is set down 8 blocks in front of you, stopped, engines off. Only
  those chunks load; nothing along its route.

**Chunk loading in space (analysis; to be measured).** Three things load chunks under an
orbiting ship:
1. Vanilla player tickets: the server's whole view distance around each player, whatever is sent
   to them. Capping `getPlayerViewDistance` (what is sent, and the size of the planet view's own
   chart tickets) does **not** change these. So above `spaceViewY` the player is now also left out
   of vanilla's player tickets (`DistanceManagerMixin`, config `spaceSuppressPlayerTickets`,
   default on); the chunks they see still load through the chart tickets.
2. The planet view's chart tickets: the reduced view (3 chunks).
3. Sable: a ship whose footprint reaches an unloaded chunk is put away, unless a player is inside
   its bounds, in which case Sable loads (and if needed generates) those chunks synchronously.
   With a pilot aboard this is an unavoidable strip about the ship's width along the ground
   track. Unmanned ships simply unload at the edge of loaded chunks.
`[flight chunks]` log lines (every 5 s while a player is above `spaceViewY`) report chunks
loaded and newly generated, the level's loaded-chunk count, and per player the chunks in their
view and whether their vanilla tickets are suppressed; compare runs with the config on and off.

**Distant planet (globe)**
- Survey (`planet/globe/GlobeSurvey`, server): land height (`getBaseHeight`, OCEAN_FLOOR_WG) and
  biome on six face grids, sampled from the world generator on background threads (no chunk is
  generated or loaded). Levels 16, 32, 64, 128 (up to 256) per face side, coarse first, saved in
  the world's `data/spacemod_globe/` per dimension, size and resolution; sent face by face
  (`GlobeNet`).
- Face textures (`client/globe/GlobeClient`): explored texels use the real map (`MapStore`
  overview, 1 px per chunk); the rest are coloured from the survey (water by depth, ice/snow,
  sand, badlands, grass/forest by biome colour, rock by height, hill shading) and drawn slightly
  desaturated: approximate, but from the real generator. `/csp globe mark` tints them.
  Painted a few rows per tick (2 ms budget) on the client thread.
- Rendering (`client/globe/GlobeRenderer`, `planet/GlobeFrame`): cube-sphere mesh from the same
  face geometry (edge and corner vertices shared exactly: no cracks), centre straight below the
  camera at radius R (sea level), oriented by the local axes under the camera from the player's
  chart (mirrored like the world). Drawn in the sky pass, scaled about the camera, own depth test,
  then the depth buffer is cleared: real chunks/ships always draw over it. Sunlight from the
  shared celestial model (below), the same sun the local sky shows.
- Water underlay: under your render distance the globe is covered by plain local water colour
  (same sunlight), fading out over the outer quarter, so real water whose sea bed isn't drawn
  shows water under it, not the globe's map or night side. Nothing is cut out (no holes); fades
  away above the build limit.
- Transition: fades in from camera Y 120 to Y 200; terrain fog is pushed out by the altitude
  while it shows. Client config `config/spacemod-globe-client.toml`.
- Approximations: survey = generator height + biome only (no surface rules, trees, structures);
  explored overlay at 1 px per chunk; the flat terrain near you is sheared up to ~30 degrees near
  cube corners relative to the true sphere (the globe follows the sphere).

**Celestial model and local sky**
- `orbit/Celestial`: one model for everything. Time = game ticks / 20 (the orbital physics'
  clock; vanilla /time is not used). Planet rotation about +Y at `siderealRotationRate()`, which
  the physics also uses (Flight.frame; currently exactly 2 pi / 1200 s, unchanged). Sun and moon
  are `Ephemeris` objects (inertial direction as a function of time): a temporary fixed star in
  the equatorial plane (noon over longitude 0 at t = 0) and a temporary moon on its own inclined
  8-day orbit; phase comes from the sun-moon angle. Both are to be replaced by the real star
  position and moon orbit.
- Day length: the solar day stays 1200 s (20 minutes). With a year Y (prograde revolution) the
  sidereal rotation becomes 1/P_sid = 1/1200 + 1/Y (20-day year: 1142.9 s); `yearSeconds` feeds it.
- `planet/SkyMath`: from the local axes under the observer (latitude, longitude and the face's
  orientation), the sun/moon direction in your sky, elevation, true-horizon dip with height,
  local solar time, and a vanilla-equivalent celestial angle matching the elevation over the
  ground below you (the same point the globe lights).
- Client (`client/sky`): `ClientLevel.getTimeOfDay`/`getMoonPhase` come from `LocalSky`, so
  vanilla's sky colour, fog colour, star/cloud brightness, sunrise glow strength and the client
  light-level darkening follow the local sun; `LocalSkyRenderer` replaces the overworld sky on
  round planets (sun and moon at their true azimuth/elevation, sunset glow under the sun, stars
  fixed in space turning with the planet and visible by day above the atmosphere, sky fading to
  black above the build limit). `/csp sky` shows the numbers; `/csp sky offset <h>`
  shifts the visual clock for testing. Config `localSky` in spacemod-globe-client.toml.
- Offline (`tools/orbit-tests/SkyTest.java`, `sky-last-run.txt`): subsolar point 90 deg, opposite
  side -90 deg, sunrise/sunset 90 deg either side with the right morning/evening, noon elevation
  90 - |latitude| at 45/80/89 N and 60 S, -60..60 over a day at 30 N, globe lighting = sine of the
  sky's sun elevation at every point and chart (incl. turned faces) to 1e-16, continuous across
  face edges, phases cycle over 8 days, physics rotation rate bit-identical.
- **Server daylight** uses `planet/LocalSun` for location-dependent sky darkening,
  mob sunburn and villager schedules on round planets. Other mods that read the
  global clock directly may disagree with the local sky. The visual clock offset
  affects only the client.

**Pregeneration** (`/csp pregen start [parallel]`, op; `status`, `stop`, `restart`): generates
every real face chunk of the planet you're on (6 x (circumference/64)^2: 24,576 chunks at 4,096, 393,216 at
16,384), skipping the unused gap areas of the flat layout. Automatic generation is enabled by
default with `autoPregen = true` and `pregenParallel = 24`. Each chunk is held by a `spacemod_pregen` ticket until it is generated, then released to save and unload.
Progress is saved (`data/spacemod_pregen.dat`), so `start` after a stop or restart resumes.
Afterwards a ship crossing the world only reads chunks from disk.

**Diagnostics** are available with the server setting `diagnostics = true` (off by default).
- `[flight calib]` once a second while engines fire: Sable mass, engine count, configured and
  applied thrust, weight and TWR at the current altitude, expected and measured non-gravity
  acceleration.
- `[flight probe]` while coasting above the atmosphere: each tick is compared with an exact coast
  from the previous tick (position, velocity, attitude). Any jump over 0.05 m, 0.05 m/s or 0.2
  degrees is logged at once with its cause (rails switch, edge teleport, coordinate patch
  change); a summary every 200 ticks.
- `[flight] off rails` lines give each rails session's length, edge teleports, worst distance
  from the exact orbit and attitude drift.
- `/csp orbit cycle <ticks> <n>` (op) alternately forces physics mode and allows rails,
  n times, for repeated switch tests.

**Limits of this milestone**:
- Rails only for one-body ships; joined ships (bearings, propellers) stay in physics mode.
- An unloaded ship stays where Sable holds it until it is recovered or its chunk loads; it is
  not simulated while unloaded (only placed along its orbit when it loads).
- For fuel, automatic burns and travel between worlds, see the later flight guidance
  and solar system sections.

## Curved world from altitude (Nov 27)

To make the climb from the surface to orbit seamless, the real world is bent into the planet's
curve as you rise (`client/globe/Curvature`, in the vertex shaders' `spacemod_warp`, so terrain,
water, entities, ships, particles and block outlines all bend; frustum culling uses the bent
boxes so far chunks that drop into view aren't culled). A point at horizontal distance s and
height h above sea level is drawn at angle s / R around the planet at radius R + h, exactly on the
globe's sphere (same centre: R + camera height straight below), so the terrain's edge meets the
globe with no step. Near the camera the angle is measured at the point's own height instead
(weight 1 / (1 + (s/96)^4)), so your ship and anything close keeps its size (a block 16 away at
camera height moves 0.16 blocks, horizontal scale 1.0001). The drop uses the stable form
y cos th - (R + h_cam) 2 sin^2(th/2) for 32-bit GPU floats. Blended in with camera Y over
`curveStartY` 90 .. `curveEndY` 150, finished before the globe fades in (`fadeStartY` 130 ..
`fadeEndY` 200), so whenever the globe shows the terrain already lies on it (with both bands at
120..200 the half-bent terrain's edge stood above the globe and the globe looked "way lower");
`spacemod-globe-client.toml`, `curvature` true. **On the ground too (Dec 10):** `groundCurve`
(0..1, default 1) of the true curve shows below `curveStartY`, so a small world looks small: the
ground falls away 3 blocks at 64 and 12.5 at 128 on the 4096 Overworld (R 652), 24 at 64 on
Charon (R 81), and from 3 blocks up the horizon is 63 blocks away on the Overworld, 31 on Miranda,
22 on Charon (125 on a 16384 Overworld). Things near you hardly move (0.02 blocks at 5 on the
Overworld, 0.2 on Charon), so building and aiming work as usual. Set `groundCurve` 0 for the old
flat ground.
Vanilla also skips sections more than the render distance (in blocks) above or below the camera
(`SectionOcclusionGraph.getRelativeFrom`), so above ~128 blocks over the ground at 8 chunks
nothing was drawn (F3 "C: 0/6936"); on round planets with curvature on,
`SectionOcclusionGraphMixin` extends that vertical limit down to the bottom of the world (the
horizontal render distance is unchanged).
The globe's brightness under the camera is matched to vanilla's lighting of the real terrain
(lightmap at full skylight: `getSkyDarken` from the local time of day, the bluish night tint,
the brightness setting; `GlobeRenderer.lightMatch`): at night the terrain was lit about
(0.31, 0.31, 0.49) against the globe's 0.12, so the render-distance patch showed as a lighter
square. The globe is only scaled (its own sun shading stays), and the match fades out over
Y 300..450, above which real terrain isn't drawn (the server sends 3 chunks above `spaceViewY`
400), so the night side seen from orbit stays dark.
The square, stair-stepped edge of render distance (and real water looking paler than the globe's
ocean, since you see the seabed through it) is blended away: terrain fragment shaders
(`rendertype_solid/cutout/cutout_mipped/translucent/tripwire`, `ShaderPatch.patchFragment`)
drop a growing share of pixels with a 4x4 ordered dither past `fadeStart` until none are left at
`fadeEnd` (flat horizontal distance from the camera, passed from the vertex patch as
`sm_HDist`; vanilla's fog distance can't be used because at altitude it is the vertical
distance), so the globe drawn behind shows through in a soft circle. Only while the globe is
drawn: from the very edge at the start of its fade-in to 60%..95% of render distance when fully
in. The water underlay now ends at 60% so the faded zone shows the globe's map, not plain water.
All five patched shader pairs compile and link with glslangValidator.
The sky thins with height (`LocalSky` space factor): it starts darkening 170 blocks below the
atmosphere's top (the build limit, Y 320 on the test world), as thin^1.6 so low flight stays
blue (Y 226 about 20% darker, Y 316 about 75%), and is black with stars 30 blocks above the top
(it used to stay fully blue up to Y 320 and fade out only over Y 320..470). Visual only:
blocks, collisions and aiming stay flat. Checked offline (`tools/orbit-tests/CurveTest`): ground
lands exactly at radius R and arc s at 16-400 blocks (drop 7.7 blocks at 100, 28 at 192 on the
652-radius test planet); the patched vanilla shaders (solid, translucent, entity, lines,
particle) compile with glslangValidator.

## Flight guidance and maneuver nodes (Nov 27)

**Direction markers (HUD).** While riding a spacecraft, the screen shows KSP-style markers for
prograde / retrograde (gold), normal / antinormal (purple), radial out / in (cyan), the maneuver
burn (blue diamond, with the delta-v left) and the ship's own thrust axis (white "-^-"). They are
directions in space (`orbit/Maneuver.frame`: prograde = v, normal = r x v, radial = prograde x
normal, all inertial/orbital, not surface-relative), turned into the body frame with the true
clock (`Celestial.toBody`, never the sky's debug offset) and into client axes at the camera
(`GlobeFrame.Axes`), then projected at AFTER_SKY (`client/flight/GuidanceMarkers`).

**Attitude hold (Flight Computer).** H cycles PROGRADE, RETROGRADE, NORMAL, ANTINORMAL, RADIAL
OUT, RADIAL IN, MANEUVER (only with a node), OFF; shift+H turns it off. The server turns the
target into a world direction each tick (`Flight.guidance`: w = M B^T d, the inverse of the
attitude map), and the Flight Computer turns the ship's thrust axis (sum of the engines' pushes,
else its nose) onto it: rate limited by turnRate, braking in time (speed <= sqrt(1.2 a angle)),
through the same reaction-wheel rate control as manual steering. Pitch/yaw input overrides the
hold while held; roll still works during a hold. The HUD shows the hold and how far off it is.
Imitation test (`tools/orbit-tests/HoldTest`): 180 deg in 5.2 s with under 1 deg overshoot;
tracking prograde on an 85 s orbit lags about 2 deg (no feed-forward yet).

**Orbit planning on the world map (M).** In a spacecraft, the world map also shows the orbit,
the post-burn path, apsides, impact, the ship and the maneuver node (`client/flight/NodePlanner`)
over the explored terrain, in the planet's frame as the orbit lies right now (it drifts slowly
against the ground as the planet turns), and zooms out until the whole orbit fits. Lines are solid
sub-pixel lines about 2 real pixels wide; the panel (top right), the hint line and the labels are
drawn at 70% so they stay out of the way; ? shows all the controls. Apoapsis and periapsis are KSP-style pins
(filled "Ap" / "Pe" tag with a pointer to the spot, altitude beside it, time to it on hover): blue
for the current orbit, orange for the orbit after the node (times counted from now through the
node). Shown for any orbit with e > 2e-5. (A separate 3D orbit map on O
was tried and dropped as redundant: its files are in `_to_delete/`.)

**KSP-style flight HUD (`client/flight/FlightHud`).** While riding: a navball at bottom centre
(sky / ground around the ship seen from outside, drawn per pixel at the screen's resolution;
pitch lines every 10 deg, heading lines every 30 deg, N/E/S/W on the horizon, the orange heading
chevron fixed at the centre, and the prograde / normal / radial / maneuver markers on the ball),
with the heading readout, the speed box (Surface below the atmosphere top, Orbit above), a pitch
readout, a throttle gauge, the hold modes (H) with the pointing error, and the node countdown /
burn time / start / delta-v left with a bar (or Ap / Pe without a node). Altitude sits at top
centre with on-rails and impact notes. The ship's roll comes from the Flight Computer's top (or,
when that is the thrust axis, the side opposite its front), sent as `top` in telemetry (registrar
"3"). While piloting, the hotbar, hearts, food, armour and XP bars are hidden.

**Flying from the map.** In flight the navball cluster also shows on the M map (bottom right),
and the ship can be flown from there: WASD / QE steer, R / F throttle, Z full, X cut, H hold
(keys are read from the keyboard directly, since Minecraft doesn't update key bindings while a
screen is open; Ctrl+key doesn't steer). Delta-v is set with the node's handles. The map's view
is fixed in space while flying: the planet turns under it (redrawn whenever that moves the picture
half a pixel), so the orbit holds still on screen like KSP's map view.

**Map view frame (G, or click the "View:" button).** Space-fixed is the default: the view holds
still against the stars and the planet turns under it, so the orbit holds still on screen.
Planet-fixed holds the view over the ground; the orbit then drifts west as the planet turns.
Space-fixed keeps up by turning the view whenever the planet's turn would move the globe's rim
by a quarter pixel (about every 0.5 s); an earlier version measured that move at the view's centre
latitude, which near a pole made it update only every 12 s to 2 minutes, so the orbit appeared to
drift with the ground and snap back. A starfield (fixed inertial directions, seen past the globe)
shows the frame: still in space-fixed, wheeling slowly in planet-fixed.
These small turns no longer cause a blurry quick redraw: the sharp picture stays on screen while
the next one is drawn in the background (an unfinished one is completed rather than restarted),
and everything drawn over the map (orbit, track, stars, grid, cursor) uses the longitude of the
picture actually showing, so it all stays lined up. Dragging and zooming still redraw at once.
Display only: the ship, orbit, node and simulation are untouched. G was checked first: no
binding in the options and no other use in the mod; it is a normal rebindable key binding
(`key.spacemod.map_frame`).

**Predicted ground track.** The point under the ship over the next two orbital periods
(`NodePlanner.drawGroundTrack`): each predicted position is turned into the planet's frame with
the planet's rotation at that predicted time, so each orbit's track lands about 360 x P / day
further west (25.6 deg per orbit at 300 m). It follows the post-burn orbit after a node, ends at
an impact (red X with its time), and on an escape path stops after 600 s or 20 planet radii.
Drawn dashed in pale yellow on the ground (the second orbit fainter), with direction chevrons and
time ticks ("+1:00") at round intervals, under the solid blue orbit; the panel has a legend.
Offline test: `tools/orbit-tests/GroundTrackTest` (westward shift per orbit exact, impact end
matches the predicted impact time, escape bound).

**Diagnostic logs are off by default.** Client: `[debug] diagnosticLogs` in
`spacemod-globe-client.toml` (globe draw times, slow frames, map recorder notes, the map's
frame-lock check). Server: `diagnostics` in `spacemod-server.toml` (calibration, probes, traces,
slow ticks, view rebuilds, pilot tickets) now defaults to false (the dev run's config was set to
false too). Event logs (rails on/off, maneuver done, seat mounts) still appear.

**Less thrust in space.** `spaceThrustScale` (server config, default 0.1) scales engine thrust
above the atmosphere, fading in over its top 100 m so launches keep full power. With one engine
on a 38.5-mass craft, full thrust was 39 m/s^2 against a 70 m/s orbit (a 0.2 s burn moved Ap by
thousands of metres); now 3.9 m/s^2. Burn-time estimates use it.

**Maneuver node.** One node per ship:
- Click the orbit to place it (or N, at the next apoapsis). Drag the blue diamond along the path.
- Drag its six handles to add delta-v: gold prograde / retrograde, purple normal / antinormal,
  cyan radial out / in (filled = plus, hollow = minus). 0.1 m/s per pixel; shift x10, ctrl x0.1.
- Keys: arrows nudge the time, 1 / 2 snap to Ap / Pe, Backspace zeroes the delta-v (WASD/QE
  steer the ship in the map).
- Cancelling: the panel's Delete node button, Del or N, or right-click the node removes it;
  Revert (Ctrl+Z) restores the node as it was when the map was opened.
- Orange path = orbit after the burn (now drawn in its true 3D plane), with new Pe / Ap / e /
  inclination.
- Estimated burn time is delta-v divided by full-throttle acceleration, accounting for engine
  tier, altitude and ship mass. Start half that time before the node.
- When the burn is done (under 0.1 m/s left, or overshot) the server removes the node and turns
  a MANEUVER hold off. While burning, the orange path uses only the delta-v left; an open map
  follows the server's node whenever you're not editing it.
- Hold modes on the HUD are KSP-style symbol buttons (off, prograde, retrograde, normal,
  antinormal, radial out, radial in, maneuver); in the map they can be clicked.
- The server fixes the node's delta-v as an inertial vector when it is set or edited, then counts
  what the engines apply (velocity change beyond a free coast, thrusting ticks only). The
  MANEUVER hold points along what is left; throttle is manual.

**Instant-burn preview: limits.** The preview treats the burn as instantaneous. Measured against
a simulated finite burn held fixed along the node direction (`tools/orbit-tests/ManeuverTest`,
on a 300 m orbit with an 85 s period): a burn over 4 deg of the orbit put the new apoapsis 0.07%
of the raise off; 17 deg, 1.2%; 84 deg, 22%; 169 deg, 54%. So the map says nothing below 5 deg,
"approximate, start at T-x" up to 20 deg, and "unreliable, split it" beyond. Circularisation and
a 30 deg plane change behave the same way (0.7 s burn: exact; 18 s burn at 2 m/s^2: 2 deg of
inclination left). Our orbits are short (minutes), so even modest burns span many degrees.

For automatic throttle and cutoff, use **B** or the map's **Auto burn** button.
The solar system section describes the controller and its cutoff tolerance.

## Solar system and spaceflight (Nov 28 – Dec 6)
Everything below runs on patched conics: each body has a circular orbit, a sphere of influence
(SOI = a·(m/M)^0.4, checked for overlaps) and a gravity GM = g·R². Sizes scale with the world size
chosen at creation (the numbers below are for the 4096 test world unless noted). `/csp help`
lists every command; each feature has a `/csp test ...` that reports PASSED or the problems.

### Bodies
| Body | Goes round | World | Gravity | Notes |
|---|---|---|---|---|
| Sun | — | `spacemod:sun` (landable surface) | lighter than real, so in space and on the surface agree | round disc in every sky, glowing ball on the map; pregenerated last |
| Nether (Venus's place) | Sun, 0.33 × the Overworld's distance | `minecraft:the_nether`, round, open sky | 1 g | Overworld-like air, no portals (`planet/NetherRules`); dark ember-red sky by day, black at night (Dec 8); glowstone spires on the ground (2-6 tall, about 1 chunk in 12) and a few glowstone veins in the rock (Dec 8; toned down Dec 10) |
| Overworld | Sun | round Overworld | 11 m/s² | weather simulation, local day/night |
| Moon | Overworld | `spacemod:moon` | 1.8 m/s² | airless, tidally locked |
| Mars | Sun, 2 × | `spacemod:mars` | 4.2 m/s² | thin air, no water weather |
| Jupiter | Sun, 5 × | none (orbit only) | 2.5 R_e, 0.1 of the Sun's mass | banded texture; thick air for aerobraking; below 60 m the pressure pushes ships and EVA players back out |
| Io, Europa, Ganymede, Callisto | Jupiter | `spacemod:io` etc., half the Overworld's size | real values (1.2–1.8 m/s²) | airless, tidally locked; paterae, lineae, grooves, craters |
| Saturn | Sun, 10 × | none (orbit only) | 0.85 of Jupiter's size, 0.3 of its mass | axis tilted 26.7°; rings drawn in the sky and on the map (look only) |
| Titan | Saturn | `spacemod:titan`, half size | 1.51 m/s² | thick orange air (2.5 × the Overworld's), dunes, highlands, dark lakes; orbit tipped 15° so the rings show |
| Enceladus | Saturn | `spacemod:enceladus`, quarter size | 0.6 m/s² | airless ice, tiger stripes with geysers |
| Uranus | Sun, 20 × | none (orbit only) | 0.4 of Jupiter's size, 0.2 of its mass | on its side (axis 98°), pale cyan; narrow dark rings (9, epsilon the brightest) |
| Miranda, Ariel, Umbriel | Uranus | `spacemod:miranda` etc., quarter size | 0.5 / 0.8 / 0.7 m/s² | airless; Miranda's coronae and Verona Rupes (an 80-block cliff), Ariel's chasmata, dark Umbriel with bright Wunda |
| Titania, Oberon | Uranus | `spacemod:titania`, `spacemod:oberon`, half size | 0.9 / 0.85 m/s² | airless; Titania's long canyons and frost, Oberon's dark-floored craters and a 90-block mountain |
| Neptune | Sun, 33 × | none (orbit only) | 0.39 of Jupiter's size, a little heavier than Uranus | axis 28.3°, deep blue with the Great Dark Spot; faint rings with the Adams ring's bright arcs |
| Triton | Neptune, backwards (157°) | `spacemod:triton`, half size | 0.78 m/s² (real) | airless; pink south polar cap with dark geyser plumes, cantaloupe terrain, young plains with flat walled basins |
| Pluto (dwarf planet) | Sun, 44 ×, orbit tilted 17.1° | `spacemod:pluto`, quarter size | 0.62 m/s² (real) | airless; axis turned over (119.6°), spins once per Charon orbit so Charon hangs still in its sky; Sputnik Planitia (flat nitrogen-ice basin with convection cells) on the far side from Charon, blocky ice mountains on its west edge, dark red Cthulhu |
| Charon | Pluto, in its equator | `spacemod:charon`, eighth size | 0.45 m/s² | airless; red Mordor cap at the north pole, a belt of 25-block canyons, Kubrick Mons in its moat; Pluto hangs still in its sky |

Data per moon/planet: `dimension`, `dimension_type`, `dimension_physics` (Sable gravity/pressure),
`worldgen/noise_settings` (with the `spacemod:planet` density wrapper and the body's
`<name>_height` / `<name>_climate` density functions) and its biomes. Terrain is pure sphere
functions in `worldgen/` (`MoonTerrain`, `NetherTerrain`, `JovianTerrain`, `SaturnTerrain`, `UranusTerrain`, `TritonTerrain`, `PlutoTerrain`, ...).
Uranus's moons orbit in its sideways equator, so their orbits stand almost upright to the planets'
(moon gravities are raised from the real 0.08–0.38 m/s² so walking works).
Round worlds are pregenerated in the background (`planet/Pregen`).

### Getting between them
- **Hand-off:** climbing past the hand-off height (600 m; 300 m on airless moons) moves the ship
  into the shared `spacemod:space` dimension, into a free-falling "bubble" frame; coming down
  through it moves it back (`space/HandOff`, `space/SpaceBubbles`). Ships, players on EVA and
  items carry their motion across the boundary. The server starts the ship's position history
  in the destination dimension. A jump over 200 m resets the client's interpolated pose so
  a ship that immediately comes to rest can still appear at the destination. The old level
  stops sending tracking removals to riders who already changed dimensions.
- **Time warp** (`[` `]` `\`, or `/csp warp`): your ship's own clock, in space only; it stops
  at maneuver nodes, SOI changes and on the way down to a hand-off.
- **Planner** (`/csp plan <body>` or the map's Plan buttons): sets a maneuver node for a
  transfer, with the arrival periapsis you ask for. Works from planets, moons (to a sibling moon or
  down to their own planet) and from round the Sun.
- **All in one:** planning to another planet's moon (Mars → Io, Overworld → Titan) goes to that
  planet first; once round it, a capture node is set at periapsis by itself, and after the burn the
  plan goes on to the moon (`orbit/Onward`, `TimeWarp.onwardTick`).
- **All in one from Saturn** to Miranda, Ariel or Triton (Dec 10): these failed after the capture
  because the craft reached Uranus or Neptune far off its aim (193 km over Uranus offline) and the
  capture then left it on a wide orbit tilted against the moon's. With the course correction on
  the way it now arrives at the aimed periapsis and plans on. Also fixed: a correction to a giant
  could stop at 0.00 m/s with the periapsis hundreds of km out (its score flattened far from the
  aim; now a log scale and a last search on the periapsis alone). If a plan to a moon from an orbit
  tilted over 10° against it still finds nothing, it tries again with Lambert shots straight at
  the moon (`orbit/Lambert`). Offline: Saturn → Miranda / Ariel / Triton 4/4 each on both world
  sizes (`test chain`).
- **Tilted orbits** (Pluto, Dec 6): when the target's orbit is tilted against home's, the planner
  also tries ways out tipped above and below home's orbit plane (after the flat ones, kept if cheaper
  or the flat ones miss), so Mars, Jupiter and the Overworld all reach Pluto. Dec 8: if every
  window still misses, up to 8 spare windows are tried (tilts out to ±1 rad, each tilt's own best
  two), which fixed plans from Pluto in to the Overworld and Mars (4096 world: 8/8 each, offline).
  Dec 10: if those still miss between planets, Lambert windows (a scan of leave times and trip
  times, solved exactly round the Sun) give the way out and speed; and as a last resort a near miss
  counts when a test flight of it finds a course correction out round the Sun within the cruise's
  limit (max(5 m/s, half the burn)): the plan says so, and the game sets that correction by itself.
  16384 world, Pluto -> Overworld: 7/8 (was 4/8); 4096: Pluto -> Overworld, Pluto -> Mars and
  Overworld -> Pluto 8/8 each. Each group of searches now runs side by side on all cores
  (`TransferPlanner.runAll`), with the same plan chosen as before: on 2 cores Pluto plans took about
  a third less time (4096: 5-18 s), more on a bigger CPU.
- **Plan drop-down** (map, Dec 8): the destinations sit behind one *Plan ▾* button (click it for
  the list of *Plan to …*; a pick, another click or Esc closes it); *Auto burn*, *Warp to node* and
  *Warp off* stay beside it when they apply.
- **Point menu** (map, Dec 8): hover over your orbit to see the time to that point and its
  altitude; click it for a small menu: *Maneuver node here* (or *Move maneuver node here*, keeping
  its burn), *Warp here* (greyed out until you're in space; time warp that stops at the point; it still stops early for a node or a
  sphere of influence change) or *Cancel* (Esc too). Shift-click puts the node there at once, as a
  plain click used to (`client/flight/NodePlanner`, `TimeWarp` goal `time:<seconds>`; checked by
  `test warp`).
- **Course corrections** (Dec 10): after a plan to another planet, once you're out round the Sun
  the server plans a correction by itself and sets it as your node (if it's over 0.05 m/s), then
  checks again halfway. Time warp stops before each. Plans made in solar orbit also get both
  checks, starting after the planned burn. A successful re-plan updates the destination. On
  these small worlds every trip between planets is a hyperbola round the Sun, which the planner used
  to refuse, and its look-ahead now covers long trips in from the outer planets (`TimeWarp.Cruise`,
  `TransferPlanner`; `test correction`).
- **From a moon down to its planet** (Dec 10): Moon → Overworld, Io → Jupiter, Charon → Pluto,
  Triton → Neptune and the rest used to be refused. The planner now leaves the moon against its
  motion round the planet, so the path comes down to the periapsis asked for (the planet's usual one:
  700 m over a hand-off world, just above a giant's hand-off height). Any time works, so the node is
  within one parking orbit; no course correction follows. Offline: every moon, 4096 and 16384
  worlds, 4/4 start times each, independent coast within a metre of the aim, each plan under half a
  second (`TransferPlanner` `down`; `test moonreturn`).
- **Paths across planets on the map** (Dec 10): your path is followed across every sphere of
  influence as far as it goes: once out round the Sun, three quarters of the orbit there (up to
  400 h, enough for Pluto), and round the Sun itself as far too (it stopped at 2 h, and planned paths
  at 12 h, so trips out to the giants or Pluto ended half way, and from Saturn the planned path
  ended before it had left Saturn). Steps are long where nothing is near and short near any sphere
  of influence, so no pass is stepped over (`PatchedConics.step`); up to 6 legs (Saturn → Sun →
  Uranus → Miranda...). Offline each path takes 1–6 ms to work out. Focused on any other body (Tab
  or a click), your whole path, the planned one, the node and the editor are drawn there too
  (before, only round a giant; elsewhere your orbit was one plain conic). Shift + scroll zooms four
  times as fast (`test mappath`). After a leg round the Sun, the leg round the body you
  reach starts right where the Sun leg ends (it was drawn off its end by how far your home planet
  moved meanwhile); the ghost "X when you leave" marks only leaving home. Body names are written
  only where they don't pile up (24 px from their parent on screen, or the body in focus).
- **Auto burn** (B, or the map button) flies a node; nodes far ahead stay put on the orbit while it is
  re-measured (`orbit/NodeLock`). In vacuum, aligned burns use the ship's available acceleration
  and partial opening and closing ticks to center thrust on the node. When drag or steering
  calls for a gentler finish (under half a second of full thrust left), it
  throttles by the part of what is left along the engine and keeps firing up to 25° off (6° before),
  chasing what is left down to 0.02 m/s, so the sideways remainder from the main burn is trimmed
  instead of stalling it. While plenty is left it aims past the sideways part (counted twice from
  10:1 along:sideways, fading out by 5:1) and its hold closes 6x the angle a second near the target
  (2x otherwise), so the sideways part is cancelled early with a small lean. With the server's `diagnostics` setting on, each tick of an auto burn is
  logged (`[auto burn]`, at most 120 lines; off by default).
  The start rounds to the nearest server tick. The final pulse can go below 2% throttle to
  avoid overshooting, allowing for drag that helped on the previous tick. If it overshoots,
  the ship turns to correct the remaining velocity until the error is within 0.02 m/s.
  Run `/csp test autoburn` to check a 6 m/s upward maneuver.

### Gravity on foot (Dec 8)
- **Near the ground** every round world gives its full surface gravity up to 48 blocks above the
  ground, fading into the orbital (free-fall) value over the next 96 (`OrbitalGravity.groundBlend`;
  the ground is found by reading the blocks under you, not the heightmap, which was wrong on Charon;
  48 because a plain jump on Charon rises about 27 blocks).
  Before, on the small airless worlds the orbital blend reached down to the surface, so running
  lightened you (GM/r² − u²/r with r only a few hundred blocks: about a third of Pluto's pull at
  sprint speed, all of Charon's) and the pull changed with every step.
- **Gravity boots** (`content/GravityBoots`, Spacecraft tab): wear them and you walk, jump and fall
  with the Overworld's gravity on any world. High up and in space you still float with your ship as
  before; ships aren't affected. Recipe: lodestone over iron boots between two Create iron sheets,
  redstone under. `test gravity` checks both and your own gravity where you stand.

### Space gear and Curios (Dec 11)
Curios is now a required dependency (Gradle downloads it from `maven.theillusivec4.top`). Players
get the Curios **body**, **back** and a new **feet** slot (`data/spacemod/curios/`; which item goes
where: the `curios:body/back/feet` item tags).
- **Space Suit** (`content/SpaceGear`): one item, worn as a chestplate or in the body slot. Where
  there is no air you take `vacuumDamage` (2 = one heart) a second without one; there is no oxygen to
  run out of. Air: the Overworld and the Nether below their air ceiling (`Flight.atmosphereTop`, Y 320
  on the Overworld by default), and any dimension that isn't one of ours. No air: the space dimension
  and every other world (Mars's and Titan's air is for drag, not breathing). Seated players are not
  exempt: wear the suit in the cockpit too. Creative and spectator players aren't hurt.
  `vacuumNeedsSuit = false` (server config) turns this off. Damage type `spacemod:vacuum` goes through
  armour. Recipe: glass over a leather chestplate between white wool, iron sheets and wool under.
- **EVA Jetpack**: back slot. Floating free in vacuum, W/A/S/D, jump and sneak only move you while
  wearing it (and the slow-down near a ship only works with it); without it you drift. It never runs
  out. Recipe: iron sheets around a propeller over a fluid tank, copper sheets as the nozzles.
- **Gravity Boots** also work in the feet slot (`SpaceGear.wearing`: armour slots or any Curios slot).
- The jetpack isn't drawn on your back yet (no Curios renderer); the suit shows as armour only when
  worn as a chestplate.
- `test gear` (as a player): the slots, each item seen in its Curios slot and as armour, the
  breathing rule, the damage type, and the suit protecting you. Your slots are put back.

### Map and sky
- **Orbit map** (`client/map/WorldMapScreen`): follows the body whose SOI you're in (the Sun between
  planets), zooms out to the whole system, shows the planets with relief shading from the real
  terrain (`client/map/Relief`), the giants' textures and Saturn's, Uranus's and Neptune's rings (Uranus's narrow
rings are sampled on each ring, `GasGiant.ringSamples`, so they show at a hundredth of a radius wide).
  Round Jupiter or Saturn (no map of their own) the map is the solar system focused on the giant,
  with the full node editor, its panel and the Plan buttons, as over a planet.
  Your orbit shows its Pe and Ap from any focus. Bodies behind the home globe (Saturn behind
  Enceladus) are drawn before the globe's picture, so its edge stays clean; Saturn's shadow on its
  rings has a soft edge.
- **Sky** (`client/sky/LocalSkyRenderer`): the true-size Sun, the other bodies, the gas giants with
  exact geometry (and the rings with their shadows), and air that fades to black as you climb.
  Titan's haze lets space show through. `/csp sky` ends with how the sky was drawn and why. (Dec 6 fix: the Nether
  and Titan had no Sun or stars because `MoonEffects` registered vanilla's inherited
  `DimensionSpecialEffects.NetherEffects`, a cave sky, instead of ours; now fully qualified.) Ambient particles (the Nether's ash and spores) stop more than 48 blocks above the
  ground, so they don't hang in space over the open Nether (`mixin/client/ClientLevelSkyMixin`). In space round Jupiter or Saturn the view is built round
  the giant's nearest own moon, and moons behind the giant are hidden. A moon only partly behind a
  giant (Dec 10) is cut off at the giant's edge: the giant's near side is written into the depth
  buffer before the moon's globe (`GlobeRenderer.occludeByGiants`; `test sky` checks the geometry
  and says what is covered now).
- **Every body in the sky** (Dec 10): before, only the paired body (the Moon from the Overworld,
  the Overworld from elsewhere, Pluto/Charon) and the four giants were drawn; Mars, the Nether,
  Pluto and all the giants' moons were missing. Now all of them, farthest first so nearer ones
  cover farther ones. Each is a lit ball with its own survey map (`LocalSkyRenderer.drawPlanet`),
  with its air's rim when big enough; one smaller than 1.6 pixels (radius) at the current zoom is
  the same mapped ball made that big, with a faint halo in its colour, so through a spyglass you
  see the real body (the giants work the same way). A ball's night side is faintly lit (8%), so a
  backlit moon is a dim disc, not a black hole in the stars. Under air a far one shows with the
  stars (at night) and a big one adds light like the Moon; in space always. The paired body (the
  Overworld from elsewhere) is drawn the old way only when it is over 1° in that sky, else like the
  rest (from Io it was a lost pixel while the smaller Moon showed). Under air a ball is blended over the sky (not
  added to it: by day the Nether was a washed-out pink ball), its night side fading into the sky.
  A world whose dimension was replaced (like a Nether moved aside) has no survey map until it is
  pregenerated again: stand in it and run `/csp pregen restart`; until then it shows in its
  plain colour. `test sky` checks the
  rules and how many were drawn.

### Tests added in this period
`test mars`, `test sunsurface`, `test sunview`, `test nether`, `test jupiter`, `test jovian`,
`test saturn`, `test uranus`, `test neptune`, `test pluto`, `test gravity`, `test glowstone`, `test correction`, `test moonreturn`, `test chain`, `test mappath`, `test transfer`, `test warp`, `test nodelock`, `test autoburn`, `test relief`,
`test drag`, `test thruster`, `test gear`, `test sky` (client: the sky each world really gets) (and the
`test weather ...` family). Project notes for each feature
are in the claude.ai project ("spacemod ksp style planets").

- **Logging in in space outside every bubble** (Dec 10 fix): the new bubble's re-centring used the
  player's bounds from before they were moved to its slot, flung them out by as much again (out of the
  Overworld's sphere of influence) and the next tick made yet another bubble, further out each time
  (111 in a minute, a plain blue sky). Adopting now moves the bounds too (`SpaceBubbles.adopt`).

### Mouse movement and frame freezes

On Windows x64, `runClient` uses Java 21 generational ZGC with an 8 GiB heap
limit to reduce periodic pauses during mesh builds. For the previous 16 GiB
heap and default garbage collector, run `.\gradlew.bat -PlowPauseClient=false runClient`.
This affects only the primary Gradle development client. Installed mod jars,
the secondary client and dedicated servers keep their own JVM settings.

For the automatic test, run `/csp test mouse auto` in a private single-player
Creative or Spectator world. Start in open air or on clear ground, dismounted.
Leave the controls idle and keep the game focused. The command runs three
15-second samples with your current settings.

1. Rotate the camera in place.
2. Move away at sprint speed while turning the camera. The test uses controlled
   flight to clear terrain.
3. Fly toward a nearby ship, moving out of tracking range first if needed.
   If no suitable ship is found, explore along the original heading instead.

Allow about 45–55 seconds. The test reports FPS, worst frame, frames of at
least 100 ms and any ship arrival in chat and under `[mouse auto]` in the log.
A missing tracking packet is reported explicitly. To capture a first ship load,
start outside tracking range after launching the game. The test uses the current
dimension's ship positions and registry within 640 blocks. Moving ships can
leave the route. It creates no ships.

Use `/csp test mouse stop` or open a menu to cancel. Completion and
cancellation return you to your starting position, view and flight state.
Disconnecting, changing worlds or changing game mode can prevent that return.
Scripted camera turns bypass physical mouse input. For mouse polling and
batching comparisons use the manual commands below.

For a Windows x64 client that freezes during fast turns, leave Minecraft's Raw
Mouse Input enabled. Run these commands separately in a world. Turn continuously
for 15 seconds after each command, using the same location, FPS limit and mouse
speed. The results appear in chat and in the client log under `[mouse]`.

| Command | Effect |
|---|---|
| `/csp test mouse on` | Enable movement batching and measure frame times. |
| `/csp test mouse off` | Restore the normal GLFW event path and measure again. |
| `/csp test mouse` | Measure without changing the setting. |

The on/off commands save `batchMouse` in `config/spacemod-client.toml`. The primary
Gradle `runClient` configuration enables it on first use. Installed builds default to
off. With batching active, the client sums relative movement before each event
poll and uses Minecraft's regular camera sensitivity and smoothing. It does not
change mouse firmware, polling rate or Windows settings. Menus, other platforms,
unfocused windows and incompatible raw input registrations use normal handling.
Check that the active frame count and report count are both positive before
comparing the number of frames at or above 100 ms. The 50 ms count includes
those frames. The p95 and p99 values are the frame times that 95% and 99% of
frames finished within. Compare them while turning at the same location and zoom.
The log includes effective render distance, configured simulation distance and
the first 20 frames lasting at least 50 ms as elapsed time/duration in milliseconds.
To isolate distance changes, test render/simulation at 12/12, 16/12 and 16/16.
Let chunks settle before each run and keep mouse batching unchanged.
Cloud grids align with the corner apex. Only cells inside the unused quadrant
are omitted. The two edges of the distant cloud grid use matching offsets so
they meet when the terrain bends around the corner.

Pregeneration saves terrain to disk. The server still has to load it, activate
the chunks and prepare the copies the client sees across a face change.
The `[chunks]` log separates chunks still loading, loaded chunks waiting for
the ticking state or synchronization, and the sender's queue. The loader favors
the leading edge of the flight path and pauses speculative tickets when the
average server tick reaches 50 ms.
When a chunk is still in use, its unload callback can queue itself again.
Each unload pass processes at most the callbacks present when draining starts.
Retries stay queued until the next pass, giving the server time to finish loads
and saves. The usual save-readiness checks still apply.

Terrain culling reuses curved section bounds when only the viewing direction changes.
When the camera changes position, each render thread reuses one temporary result
for the visibility scan. Sections in the same column still share the projection
calculation. Once movement stops, the renderer caches individual bounds again.
While moving, the curved view skips projection for clean, compiled sections with no terrain or
renderable block entities. Empty sections remain in the connectivity graph. A
block edit, section rebuild or move requests a new visibility pass even when
the camera is stationary. The visible section counter excludes these skipped sections.
When the camera moves, the renderer estimates the full range of bent section
coordinates from distance and height. This can keep a little extra terrain visible
near the screen edge. Sections at the camera or near the bend limit still use
the sampled calculation. Compare standing and walking at the same render and
simulation distances with `/csp test mouse` to measure the difference.
The cache grows to cover both edges of the view up to a render distance of 32 chunks.
At planet corners, the cache stores the combined corner and curvature result,
including hidden sections. Changes to the corner view or angle invalidate it.
While walking, terrain samples share the eye and gap angles for each new view.
Sections stacked in one column also share horizontal distance calculations.
With curvature off, corner visibility uses the column footprint directly with each section’s own height.
When seamless corners are active, the renderer groups compiled terrain by solid,
cutout, mipmapped cutout and tripwire layers each frame. Translucent sorting keeps
the complete drawable list. The mouse test compares the combined size of the four
filtered lists with scanning all drawable sections four times. These are section
checks, not GPU draw calls. Block entities use the full visible
list. Each compilation pass checks the full list for changes before preparing
positions for dirty sections. The mouse test logs candidate counts and the
average number of visible and drawable sections.
With the standard client lighting engine, stacked sections share one check
for lighting readiness per column during each compilation pass. The log reports
how many checks were reused. Custom lighting engines keep their own checks.
During stationary turns, the renderer can reuse bounds in traversal order when
the same section boxes recur. It checks the new viewing angle on every pass.
The log includes these ordered hits in the overall cache hit count.
It reports render-thread time for visibility setup, chunk compilation and uploads,
terrain layer drawing, client ticks and frame presentation. The worst-frame line
shows those measurements for the same frame. Presentation includes the buffer
swap, queued render calls and event polls. Polling and garbage collection can
overlap other measurements, so avoid adding those counters to the phase times.
Each phase includes the average across complete frames,
the average for frames lasting at least 50 ms and the peak. These timings include
driver waits and exclude work done independently by the GPU or background workers.
Each section still uses its own height when the renderer checks visibility.
The renderer reuses section bounds storage on each thread to reduce temporary
allocations while walking. It recalculates the coordinates as the camera moves.
Near a corner, the renderer reuses the angle from the corner to each fixed
terrain sample on the four-block grid. Each thread stores up to about 2 MiB of
angles. The camera angle and the resulting terrain positions update as you move.
For sections that bend by at most one radian, the visibility check uses polynomial
estimates rounded outward to keep terrain inside the bounds. Larger angles still
use sine and cosine directly. This only affects culling, leaving shader geometry unchanged.

Use `/csp globe occlusion` to check the corner occlusion setting. It defaults
to on for each client session. For a comparison with both terrain effects enabled,
run `/csp globe occlusion off`, wait for the visibility graph to rebuild, then
run `/csp test mouse`. Repeat the same route with `/csp globe occlusion on`.
The switch affects only active corner views. Compare the visible section counts,
visibility time and terrain drawing time. Check both edges of the corner for gaps
and verify that newly placed or removed blocks still appear correctly.
The mouse test logs render thread cache hits, misses, slot conflicts and
changes in camera position or projection during the sample. It also counts slow
frames during which Java reported increased garbage collection time. This
indicates timing overlap and does not establish how long rendering paused.
When the JVM exposes allocation counters, the test also logs heap allocation
rates in MiB/s for the entire JVM, the render thread and each timed render phase.
These measure new allocations, not retained memory. The JVM total includes the
render thread, and nested phases can overlap. The test leaves JVM settings unchanged.
The log lists the six largest non-render allocation sources by thread name,
grouping numbered workers together. Only threads present at both ends of the
sample are included, so short-lived workers can be missing from this breakdown.
The `Terrain mesh builds` line separates render-thread builds from all background
builds, even when Minecraft temporarily renames a worker. It counts builds that
start and finish during the test. The `SHIP_RENDER` timer covers Sable's culling,
section drawing and block entity rendering. Its time can overlap terrain time.
To measure ship arrival, start the test before entering tracking range. The log
reports the slowest frame containing a ship tracking packet separately from the
worst frame overall. Ship setup can run inside queued client tasks, and game
rendering includes terrain and ship drawing. Avoid adding these overlapping times.
Client setup preloads Sable's ship, plot, interpolation and render data classes
once per launch. Search the log for `[tracking] Preloaded` to see the startup cost.
Sable still creates the ship and its buffers when the tracking packet arrives.
For a first-arrival comparison, restart the client outside ship tracking range
and approach the same ships at the same render distance.

Client setup also generates cloud pixels for Jupiter, Saturn, Uranus and Neptune.
Search the log for `[sky texture] Prepared gas giant clouds` to check the startup
cost. The four pixel arrays take up to 8 MiB and each is released after its
first texture upload. This keeps cloud generation out of the first frame where
a planet appears in the sky or on the map.

During terrain compilation, the outer block loop reuses one pose and its matrices
per section build. Each draw copies the parent transform and normal state.
Nested model transforms and custom pose stacks keep their usual behavior.
The mesh builder reads ordinary blocks from the terrain snapshot and substitutes
mirrored neighbours at corner seams. Weighted terrain models use indexed lookup
for random-access lists and preserve the original weight order and random draw.
The renderer still tests visibility at the new angle and recalculates the bounds when the
camera moves or the planet size or curvature changes. Use `off` for absolute pointing
devices or if another mod depends on individual mouse callbacks.

### Interpreting seam and rendering diagnostics

- For a frame-time comparison, stand in one place with the minimap visible for
  30 seconds, then repeat with **Toggle minimap** disabled. The full debug screen
  hides the minimap, so keep that setting consistent. The minimap waits ten ticks
  between completed scans and starting a new one while you stand still. Moving
  to another block or changing zoom bypasses that wait.
- Planet rings reuse their geometry and colors across frames. Shadows and projected
  positions still update every frame. Distant planets use fewer vertices. Zoom
  in to check ring edges and shadows, then check them again at normal field of view.
  Survey writes invalidate cached sky maps. A refresh with unchanged pixels keeps
  the existing GPU texture.

- A walking seam crossing should leave the sky and nearby blocks stable. Check
  `[corner tour]` for gaps, position jumps and blocks that moved on screen.
  A distant teleport between corners can require a new view and fresh terrain.
  Large position corrections reset the client speed sample.
- `[chunks]` reports paired replacements, expired copies and nearby clears. A pair
  retires the previous chunk and delivers the new one together. Stale copies are
  cleared after four ticks or when they enter the nearby 7x7 square. The sender
  prioritizes that square and expiring swaps, then limits ordinary work based on
  recent packet cost and time already spent in the tick.
- Veil can warn about a missing Iris pipeline when Iris is absent. The vanilla
  translucent emissive shader can also warn about an unused `Sampler2`. Check for
  separate compile or link errors if terrain disappears.

## Deferred work
- **Local daylight compatibility.** Check remaining global time consumers, especially
  third-party mechanics, against the local sky before changing their behavior.
- **Visual polish.** Sky/globe details: atmosphere limb glow, terminator softness, night-side city
  lights, moon on the globe, better water underlay blending, marker icons as textures.

## Ideas / next steps
- ~~Real moon terrain (noise settings, craters) instead of flat~~ (done)
- ~~Orbit/space dimension with zero gravity, travel by reaching a height limit~~ (done: `spacemod:space`, hand-off)
- Rocket engine blocks (look at Create Propulsion: Simulated for thruster examples)
- More bodies: Minmus-style tiny moon (Mars, the Nether, Jupiter, Saturn and their moons are done)
