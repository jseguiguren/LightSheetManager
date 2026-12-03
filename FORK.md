# This fork

A fork of [micro-manager/LightSheetManager](https://github.com/micro-manager/LightSheetManager),
used on a SCAPE light-sheet microscope. `main` follows upstream `main`; each change here is a
branch off `main`, one logical change per pull request.

## How a change goes upstream

1. Write the change so upstream could take it unchanged: no site-specific names, paths or
   assumptions. A change that cannot be written that way is marked fork-only below.
2. Keep fork-only edits (this file, the CI jar download) in their own commits, so an upstream
   branch can leave them out.
3. To propose it: branch from upstream `main`, cherry-pick the change's commits, open the pull
   request against `micro-manager/LightSheetManager`, and fill in the Upstream column here.
4. When upstream merges it, merge upstream `main` into this `main` as usual and mark the row
   merged.

## Changes

Upstream: `candidate` (not proposed yet), a pull request link with its state, or `fork-only`.

| Change | Fork PR | Upstream |
|---|---|---|
| Restore the sheet after a SCAPE run | #1 | candidate |
| CI builds against the Micro-Manager nightly the rig runs, and runs the unit tests | #2 | fork-only |
| Per-camera flip of the Live view (Camera tab), never applied to acquired data | #2 | candidate |
| The camera panel and the channel table follow loaded settings (they kept stale camera boxes and rows) | #4 | candidate |
| Update Offset reads the piezo through the Core (a failed read made 0 the offset) | #4 | candidate |
| Piezo and Autofocus panel on the Experiment Setup tab: reference, live piezo, Test autofocus with a plot of its scores (scapecontrol ADR-0037) | #4 | fork-only |
| Default slice step 1 µm (upstream 0.5 µm); saved settings keep theirs | #4 | fork-only |
| Experiment Setup tab: cameras, one exposure, volume as range along the scan and step in µm (sheet angle from the Settings tab, odd slice counts, the value typed as the effective range, range + 2g from the crop, or the actual range), channels, time points, named positions, configuration groups (lasers in %), Snap, Live, test volume, Stop, the run's status and progress bar; a test acquisition shows the Live flip | #4 | fork-only |
| Main window 70 px taller (750), so the Experiment Setup tab's autofocus panel and status row fit | #4 | fork-only |
| Deskewed slice view (Camera tab: Off, Top, Middle, Bottom): during galvo-scan runs a window shows a slice parallel to the coverslip per camera, built on the CPU as the planes arrive; never saved | #9 | candidate |
| Deskewed Live (Navigation tab): one camera cropped to a 128-row band at Top, Middle or Bottom, its own scan and exposure, volumes back to back on hardware time points until Stop, nothing stored; the crop and the user's timing are put back afterwards | #9 | candidate |
| Deskewed Live: the slice in an ImageJ window; scan as effective or actual range; binning (band of 256 sensor rows at any binning); the camera's original binning and crop restored on Stop, or kept with "Keep deskewed live settings" (other runs refused meanwhile); the Experiment Setup tab's Positions beside it, usable during a live run, and the position readouts kept running | #10 | candidate |
| Setup file (scapecontrol ADR-0041, `scape-setup` v1): "Save setup" on the Experiment Setup tab, and "Send to scapecontrol", write, without a dialog, `<Save Settings directory>/config/<prefix>.scape-setup.json` (the directory is the experiment's folder; refused when its `raw/` holds data, or the prefix is not a plain name), holding LSM's acquisition and plugin settings verbatim, each active camera's ROI, binning and Live mirror, the Devices panel's voltages and presets, and the Stage Position List; the profile keeps its path (`LSM_LAST_SETUP_FILE`). Reads only; sets nothing | #11, #12 | fork-only |

## Fork-only pieces

- `.github/workflows/test.yml` downloads `MMJ_.jar` from a pinned Micro-Manager nightly
  (`MM_NIGHTLY`) and checks its SHA-256 (`MMJ_SHA256`). After the rig moves to a new nightly,
  update both lines together. Upstream builds against its own copy of the jar.
- The same workflow keeps the built plugin jar as a run artifact (30 days), named for the
  commit: the PR's Checks page, the run, Artifacts.
- `.github/workflows/release_jar.yml` comes from upstream unchanged and runs on a push to `main`
  that touches `pom.xml`; it would tag and release from this fork too.

## Effects to know about

- Live view orientation adds a step, "Light Sheet Manager Live View Orientation", to
  Micro-Manager's On-The-Fly Image Processing pipeline the first time a flip box is ticked on the
  Camera tab, and opens that window. Micro-Manager saves the pipeline in the user profile. If this
  plugin jar is later replaced by one without the step (upstream LSM before it takes the change),
  Micro-Manager cannot rebuild the step at startup, logs "Failed to reload pipeline" and drops
  the steps saved after it. Before going back to such a jar, delete the step in that window.
- Deskewed Live (Navigation tab), learned at the rig on 2026-11-29:
  - The slice is shown in a plain ImageJ window. A Micro-Manager display of a rewritable RAM
    datastore, opened from the plugin, stayed at "Waiting for image" while every update went into
    the store without an error, with and without display settings for each channel. Why was not found.
  - The first binning or crop change after a run on a narrow band takes 43 to 77 s inside the PVCAM
    adapter, right after it resizes its frame buffer (about 1100 frames for a 4x4, 64-row band); the
    same change takes 4 to 6 s before a run. "Keep deskewed live settings" avoids it between live
    runs. While it is ticked, and while a live run sets the camera up, every other run from this
    window is refused, so no acquisition runs on the band. The refusal does not reach scapecontrol:
    it builds its own `LightSheetManager` instance (scapecontrol D-95), so a scapecontrol run would
    acquire on the band. Untick it before running from scapecontrol.
  - Readout follows the sensor rows whatever the binning, so binning speeds a volume up only through
    the shorter exposure its larger pixels allow. Measured frames: about 11.3 ms on the 2x2 band at
    10 ms exposure, about 6 ms on the 4x4 band.
  - A live run keeps position polling on (other runs stop it) and lets positions be added: it uses
    no positions itself.
  - Live settings kept when LSM closes are not restored; Micro-Manager's startup preset sets the
    binning again at the next start, and the crop resets then.
