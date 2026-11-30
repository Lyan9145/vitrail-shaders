# NVIDIA DLSS and Frame Generation

Vitrail can hand the world to **NVIDIA DLSS Super Resolution** instead of FSR 1.0, and can add
**NVIDIA DLSS Frame Generation** on top. Both go through NVIDIA's Streamline SDK, which the mod
loads at startup from a folder you name. Nothing of NVIDIA's is inside the jar.

## What you need

- Windows, an NVIDIA RTX card, the game on the Vulkan backend, and a shader pack loaded. Like
  the render scale, DLSS only runs while a pack draws.
- NVIDIA's **Streamline SDK**, from the
  [Streamline releases](https://github.com/NVIDIA-RTX/Streamline/releases). Vitrail is built
  against 2.14.16. Unpack it anywhere. The folder Vitrail wants is its `bin/x64`, the one holding
  `sl.interposer.dll`, `sl.dlss.dll`, `sl.dlss_g.dll`, `sl.reflex.dll`, `sl.pcl.dll` and the
  `nvngx_*.dll` files.
- For frame generation, a card Streamline offers it on, which NVIDIA limits to RTX 40 and later.
  See [Older cards](#older-cards) for the RTX 20 and 30 series.

## Setting it up

Create `vitrail/dlss.properties` in the game folder, next to `vitrail/pack.txt`:

```properties
upscaler=dlss
preset=k
framegeneration=off
streamline.dir=C:/path/to/streamline-sdk-v2.14.16/bin/x64
```

Use forward slashes, or doubled backslashes, in paths: the file is a Java properties file. Without
`streamline.dir`, Vitrail looks in `vitrail/streamline` under the game folder, then in the
`vitrail.streamline.dir` system property.

Then start the game. **Streamline is only loaded at startup**, because it has to wrap the Vulkan
instance before the game creates it. It is loaded when this file asks for DLSS or for frame
generation, and not otherwise, so a game that never asks runs Vulkan exactly as before. The log
says what happened, in a line starting `Streamline 2.14 loaded from`, followed by which features
this card supports.

The three settings are also on Vitrail's page under Video Settings, beside the render scale:

| Setting | What it does |
| --- | --- |
| **Upscaler** | FSR 1.0 or NVIDIA DLSS. Switching back to FSR takes effect at the next frame. Choosing DLSS in a session that started without Streamline takes effect at the next launch. |
| **DLSS Preset** | The DLSS model. Default leaves the choice to the driver for each mode. K is the transformer model for quality. L and M are sharper and steadier at low render scales. J is close to K. |
| **Frame Generation** | Off, Auto, 2x, 3x or 4x: how many frames are presented for each rendered one. Auto picks the fewest that fill the display. Needs DLSS as the upscaler. |

**The render scale picks the DLSS mode.** At 100% DLSS runs as DLAA, its anti-aliasing at full
size, which FSR has no equivalent of. Below that, the nearest of DLSS's own ratios is used:
Quality around 67%, Balanced around 58%, Performance at 50% and Ultra Performance at 33%. The
log line `DLSS mode ... accepts ... to ...` gives the range of render sizes the chosen mode takes.

**Turn the pack's own TAA off.** DLSS moves the camera by a fraction of a pixel every frame and
rebuilds detail out of that movement. A pack's own TAA does the same thing with its own offsets,
and the two fight. In Complementary that is `TAA_DEFINE=0`. Most packs call it TAA or temporal
anti-aliasing in their settings.

**Frame generation wants VSync off.** NVIDIA supports VSync with frame generation on Direct3D 12
only. The game's FPS counter counts rendered frames, not presented ones. While frame generation
runs, the log prints a `DLSS Frame Generation:` line every few seconds with the frames presented
for each rendered one and the two rates, which is the number that shows it working.

## Latency

Frame generation always costs latency: a generated frame never sees your input, and the newest
rendered frame is held back so the frames in between can be made from it. What you feel is the
**rendered** frame rate, so the rule is to generate only as many frames as the display can show.

- **Use Auto, or 2x.** Auto measures the rendered rate at each count it runs. It tries one more
  generated frame only while the display is not full, keeps it only if the rendered rate fell by
  less than 15%, and otherwise steps back and does not try again for 30 seconds. On a card where
  generation runs on the shader cores, as on RTX 20 and 30 cards through MFG Unlocker, every
  generated frame costs rendered frames. Measured on an RTX 3070 Ti Laptop GPU at 2560x1600 and a
  70% render scale: 63 rendered frames a second and 37 ms of Reflex latency at 2x, 44 and 44 ms at
  4x, 35 and 52 ms at 5x. Auto settles on 2x there. On cards where extra frames are nearly free it
  goes higher. NVIDIA's own Dynamic Multi Frame Generation does this job on Direct3D 12 only.
- **Reflex runs in Boost mode** while frame generation is on, which keeps the GPU's clocks up while
  Reflex keeps its queue short. `reflex=on` in `dlss.properties` uses plain low-latency mode.
- **On a laptop, use the dedicated GPU mode.** In hybrid (Optimus) mode the display hangs off the
  integrated GPU, and every presented frame, generated ones included, is copied across to it. ASUS
  calls the direct mode Ultimate, in Armoury Crate; other makers have their own name for the MUX
  switch.
- **Keep the game's own frame limiter above the rendered rate.** It sleeps after the present
  rather than before the frame, which Reflex cannot see.

While frame generation runs, the log line it prints every few seconds ends with Reflex's own
measurement of the last frames: the time from the start of the simulation to the end of the GPU's
work, to the end of the present, and the copy to the display's adapter where there is one. Compare
those numbers between settings rather than going by feel.

## Older cards

NVIDIA's runtime refuses frame generation on RTX 20 and 30 series cards, and Streamline reports
it unsupported there. The community
[MFG Unlocker](https://github.com/dashdogy/MFG-Unlocker) changes that answer, and has an
experimental Vulkan path. It is not part of Vitrail and is used at your own risk.

Vitrail can load it for you before Streamline starts, so it does not have to be renamed into your
Java installation's folder:

```properties
preload=C:/path/to/MFGUnlocker.dll
```

With it loaded, the Streamline line in the log reads `DLSS Frame Generation supported`. MFG
Unlocker writes its own log, `RTXMFG-java-*.log`, to `%TEMP%`. It was tested on an RTX 3070 Ti
Laptop GPU with MFG Unlocker 1.7.2, where it reported up to 6x.

## How it fits into the frame

DLSS takes FSR's place exactly, after the pack's whole chain and the hand, just before the
interface. It is handed:

- the finished scaled picture, tone mapped, 8 bits per channel;
- the opaque depth the engine already copies for the pack's `depthtex1`;
- the camera motion vectors the engine already draws for the temporal fold, in render pixels.

DLSS writes the window-sized picture into an image of Vitrail's own, which is copied onto the
game's colour target before the interface is drawn.

**The jitter.** Each frame, the level's projection is moved by a Halton (2, 3) sub-pixel offset
before it is uploaded, and the projection published to the pack is moved the same way. The
geometry the pack draws and the positions it rebuilds from depth therefore stay consistent. The
motion vectors are drawn through the jittered matrices and corrected back. DLSS is told the offset,
in render pixels, along the image's stored axes. If a future game version turns that convention
round, `jitter.sign.x=-1` and `jitter.sign.y=-1` in `dlss.properties` flip it. A wrong sign shows
as a soft, smeared picture even with the camera still.

**Frame generation reads turned-over copies.** The game stores its images bottom row first and
flips them in the blit that presents them. Frame generation interpolates the presented images, so
it is handed vertically flipped copies of the depth, the motion vectors (with their vertical
component negated) and the picture before the interface, on Streamline viewport 0. Its camera
constants are expressed in that orientation too. The upscaler keeps the images as drawn, on
viewport 1, so the two never compete for one set of tags.

**The hand can be held out of interpolation.** With `framegeneration.holdhand=true`, frame
generation is handed an interface alpha at the very end of each frame: every pixel the interface
drew over the picture, plus the hand with a pixel of margin, which generated frames take from the
rendered frame instead of interpolating. It is off by default, because a hand taken from the
rendered frame steps at the rendered rate, which at 4x looks worse than the slight trail it removes.
The interface has to be in the same mask, because once an alpha is tagged frame generation stops
finding the interface on its own.

**When frame generation switches.** It is switched on at the first frame whose inputs were tagged,
and off after a few frames without them (the title screen, a loading screen), when the game starts
closing, and around every swapchain rebuild. Each switch is sent between a present and the next
acquire. Switched between an acquire and its present, Streamline never signals the semaphore the
game's blit waits on, and the game hangs the next time it waits for the GPU.

## What it does not carry

Everything the [temporal fold](render-scale.md#folding-the-frames-together) does not carry,
DLSS does not get either. **The motion vectors are the camera's alone**, so a mob walking across a
still screen is handed a vector of zero, and DLSS's history clamping is what keeps that to a faint
trail.

**The hand is the exception, where the pack draws it.** It is jittered with the world, its pixels
are reprojected through its own projection rather than the world's (so turning gives it no motion
and walking gives it the bob), DLSS is handed its depth at the near plane so the world it uncovers
is seen as uncovered, and every pixel of the world whose history lands on the hand is told to
ignore that history. What no matrix carries is the hand's own animation: it sways behind the camera
as you turn and swings as you walk. Its history is therefore wrong whenever it moves on its own, and
below a render scale of 100% DLSS leans on history hard enough for that to show as a ghost. So DLSS
is also told to trust the current frame on the hand itself, fully by default. `hand.bias` in
`dlss.properties`, from 0 to 1, sets how far: lower keeps more of the hand's anti-aliasing and lets
some of the ghost back.

DLSS also runs after the pack's tone mapping and post-processing rather than before, which is not
where NVIDIA asks for it. Moving it earlier means cutting into the pack's own composite chain at a
point no pack declares.

## When it goes wrong

Every failure falls back rather than stopping the game:

- Streamline not found, or `slInit` refused: a warning in the log, and the game's Vulkan runs as
  if nothing was asked.
- A Streamline call failing during startup: the routing stops for the session, DLSS is off, and the
  game carries on with its own calls.
- DLSS failing during a frame: the render scale goes back to FSR for the rest of the session, and
  the log says which call answered what (codes are `sl_result.h`'s).
- Frame generation refused: it stays off for the session, and the log says why.

The log lines worth searching for: `Streamline`, `DLSS`, `Frame Generation`.
