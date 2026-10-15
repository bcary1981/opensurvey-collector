# Pipe Ledger: pipeline tally, weld map and as-built

Pipe Ledger is OpenSurvey Collector's pipeline module. It takes a line from pipe delivery to
the as-built:

1. **Tally** each joint as it's strung out: unique ID, mill number, heat number, length, size,
   wall, grade, coating. Check the mill data, catch its mistakes, cut PUPs.
2. **Map the welds** as the string is welded up: each weld (X-ray) number with the joint
   behind and the joint ahead, the welder and the date; bends and loose ends too.
3. **Survey the as-built** in the trench: type the X-ray number and the joints, heat numbers,
   welder and date fill themselves in. On store, the joint length, depth of cover and corridor
   are checked, and station, offset and cover are written into the point.

Everything is plain files a spreadsheet opens, so crews and the office swap them however they
like (email, USB, shared drive): no cloud account, no subscription.

## The library

Use **OpenSurvey Pipeline** (Measure → Library). It ships with the app and is also available
as `tools/feature-library/OpenSurvey_Pipeline.fxl` for FXL editors.

- **WELD** carries the weld record: `Joint# Ahead`, `Joint# Back`, `Heat# Ahead`, `Heat# Back`,
  `Welder Initials`, `Date`, `X-Ray #`, then weld type, procedure, NDE method and result,
  field joint coating, station, cover, comments and a photo.
- Points on the pipe (bends, elbows, valves, tees, test leads, anomalies, top of pipe…) carry
  `Joint #` (one joint) or `Joint# Back` / `Joint# Ahead`; they get joint details, the
  joint-length check and depth of cover.
- **TALLY** isn't measured. Its attributes give the tally screen its pick lists and required
  fields, matched to the tally's column names (not case sensitive).
- **NG** (natural ground) shots are what cover is computed from by default.
- Groups: welds and joints, fittings and valves, cathodic protection, trench and
  installation, crossings, markers and reference, integrity and inspection, plus the topo
  codes a pipeline crew also shoots.

Any library works: Pipe Ledger finds the linked attributes by name. `X-Ray #`, `XRAY_NO` or
`Weld ID` is the weld number; `Joint# Back`, `JOINT_BK` or `Joint Behind` the joint behind;
`Heat# Ahead` or `HEAT_AH` the heat ahead; `Station`, `Offset` and `Cover` (or
`Depth of Cover`) receive computed values.

## 1. Tally

**Pipe Ledger → Pipeline → Import tally / mill data** reads a CSV (comma or semicolon). The
unique ID, mill number, length and heat columns are recognised by name and can be changed in
**Setup**. Rows without an ID are skipped and listed. No mill data? **New pipeline** starts an
empty tally with your columns.

- **Find** takes the full ID, the mill number, or just the last digits: one match opens it,
  several are listed.
- Fields with a TALLY pick list show it; required fields are marked.
- **Checked · next** saves the joint, marks it checked (with the receiver's position if
  ticked) and opens the next.
- **New joint** tallies a joint that isn't in the mill data. The ID steps on from the last
  one; size, wall, grade, coating and the like carry over.
- **Mill manifest** (Files): load the manufacturer's data to check against. Any field that
  differs is shown before you save.
- **Cut pipe** (on a joint in the tally, or **Cut…** next to a joint in the weld map): enter the
  length cut off or the new length. The joint is shortened and the piece cut off becomes a
  **PUP** with the next letter: JOINT#220 at 40 ft, cut 10 ft at a tie-in, becomes 30 ft and
  **220-A** (10 ft) is added with 220's heat, size, wall, grade and coating. The next cut gives
  220-B, then 220-C; cutting a PUP again also takes the next letter of the original joint. The
  PUP ID can be changed, or the piece scrapped. The joint keeps its welds and its manifest length
  (reported as "length before cut").
- Editing a joint's length down by more than the minimum PUP length also offers a PUP of the
  remainder; answer "No" when it was a correction to the mill data.
- **Rename** changes a joint's unique ID and every weld-map record that uses it.

## 2. Weld map

Pick **Weld**, **Bend** or **Loose end**. Set the direction in Setup (downstream follows the
flow).

- **Joints go in in any order.** Pipe is shifted, cut and laid out of tally order, so nothing
  assumes the tally order: the weld map is built only from the joints each weld actually joins.
  Working downstream, the last joint ahead becomes the next joint behind and the weld number
  steps up (W0099 → W0100); you enter the joint ahead (upstream, the reverse). Only if a line
  really is laid in tally order, Setup can offer the next tally joint too.
- Type a joint's full ID, its mill number or just its last digits: a unique match fills in
  (joints that still have that side free are preferred); several matches are listed to tap.
- The joint fields say whether the joint is in the tally; the tally details of both joints
  show underneath.
- The weld details are the WELD code's own attributes (welder initials, date, weld type, NDE…),
  so the library decides what's recorded.
- A weld can't join a joint to itself or reuse a weld number. A joint that isn't in the tally,
  or already has a weld on that side, asks before storing.
- **Cut out** keeps the weld in the record as cut out and starts the replacement on the same
  joints. **Swap joints** fixes a weld entered the wrong way round.
- The list shows the map in pipeline order: welds chained joint to joint, bends after the weld
  behind their joint, loose ends at the end of their string, cut-outs last.

## 3. As-built

Measure as usual with the pipeline's job open and the OpenSurvey Pipeline library.

- Choose **WELD**: the next weld in the map (after the last one shot, in the project's
  direction) is filled in with its joints, heats, welder and date. Type a different X-ray
  number and its details replace them.
- For a bend, valve or other one-joint feature, typing the joint fills its heat number.
- On store, Pipe Ledger works out:
  - **joint length**: the distance back to the weld at the other end of the joint against its
    tally length (tolerance in Setup; 0.2 m default);
  - **depth of cover** from the closest (or last) ground shot with the ground code, a surface
    model, or the alignment profile, against a fixed minimum or a minimum by station;
  - **station and offset** on the alignment, and whether the point is inside the corridor;
  - that the weld is in the map and hasn't been surveyed already, and that its joints are in
    the tally.

  Anything off is listed before storing ("Store anyway" or "Discard"). Station, offset and
  cover go into the point's attributes, and the weld is marked surveyed in the map.

## Pipe COGO

- **Deflection**: horizontal (right +), vertical (sag +) and true deflection at the middle of
  three points, e.g. three welds through a bend.
- **Crossing**: the angle clockwise from the direction of flow at which a road, line or cable
  crosses the pipe, where, and the vertical clearance (less the upper one's diameter). Can
  store the crossing point with its angle and clearance.
- **Averaged laser**: the mean of several laser offset shots to one target, with its RMS.
- **Corridor surface**: copies route ground shots out to the corridor edges at the same
  elevation, so a single line of route topo can make a cover surface.

## Files, reports and crews

Each pipeline is a folder on the device (`Android/data/<app>/files/pipelines/<name>/`):

| File | Holds |
|---|---|
| `tally.csv` | The tally: the mill's columns, then `OS_CHECKED`, `OS_MODIFIED`, `OS_PUP_OF`, `OS_TIME`, position and station |
| `weldmap.csv` | One row per weld, bend or loose end: type, ID, joints, weld details, cut-out, surveyed point, time, position, station |
| `settings.json` | Columns, direction, tolerances, cover, corridor, alignment |
| `manifest.csv` | The mill data to check against (optional) |

**Files & reports** exports the tally and weld map as CSV, and three reports as HTML (open in
any browser, print to PDF): the tally (with the welds on each joint, unchecked joints
highlighted), the weld map in pipeline order (heats both sides, surveyed status), and the
as-built (every pipe point with the full tally record of the joint behind and ahead).

**Crews**: at the end of the day each crew exports its tally and weld map; the lead merges them
(**Merge a crew's tally, then weld map**). Per joint or weld the later change wins; a check, a
survey or a cut-out is never lost to an older copy; real disagreements are listed. Share the
merged files back for the next morning.
