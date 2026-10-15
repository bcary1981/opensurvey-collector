#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Brandon Cary
# SPDX-License-Identifier: Apache-2.0
"""
Builds the "OpenSurvey Pipeline" feature library: pipeline as-built codes for Pipe Ledger
(tally, weld map, as-built), plus the reference and topo codes a pipeline crew also shoots.

    python3 tools/feature-library/build_pipeline_library.py

writes app/src/main/assets/libraries/OpenSurvey_Pipeline.json. The FXL is written by
`export_fxl.py pipeline`. Edit the tables here, not the JSON.

How Pipe Ledger reads it (see docs/pipeline.md)
- WELD carries the weld record: Joint# Ahead, Joint# Back, Heat# Ahead, Heat# Back,
  Welder Initials, Date, X-Ray #. Typing the X-Ray # fills the rest from the weld map and tally.
- Codes with "Joint #" (one joint) or "Joint# Back"/"Joint# Ahead" are points on the pipe:
  they get joint details, joint-length checks and depth of cover.
- "Station", "Offset" and "Cover" are filled with computed values when the code has them.
- TALLY is not measured: its attributes give the tally screen its pick lists and required
  fields, matched to tally columns by name.
"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(__file__))
from build_standard_library import (  # noqa: E402
    CONDITION, CONTROL, NOTES, OWNER, build as build_standard, choice, date, num, photo, text,
)

# --- shared pipeline attributes -----------------------------------------------------------

NPS = ['2"', '3"', '4"', '6"', '8"', '10"', '12"', '14"', '16"', '18"', '20"', '22"', '24"', '26"', '30"', '36"', '42"', '48"']
SIZE = choice("Size", NPS)
WALL = choice("Wall Thickness", ["0.156", "0.188", "0.219", "0.250", "0.281", "0.312", "0.344", "0.375", "0.406", "0.438",
                                 "0.469", "0.500", "0.562", "0.625", "0.688", "0.750"])
GRADE = choice("Grade", ["Grade B", "X42", "X46", "X52", "X56", "X60", "X65", "X70", "X80"])
COATING = choice("Coating", ["FBE", "Dual-layer FBE", "FBE + ARO", "3-layer PE", "3-layer PP", "Coal tar enamel", "Tape",
                             "Wax", "Concrete weight coating", "Bare"])
SEAM = choice("Seam", ["Seamless", "ERW", "Longitudinal DSAW", "Spiral SAW", "Flash welded"])
PRESSURE_CLASS = choice("Pressure Class", ["ANSI 150", "ANSI 300", "ANSI 600", "ANSI 900", "ANSI 1500", "ANSI 2500"])
JOINT = text("Joint #", required=True, max_length=30)
JOINT_OPT = text("Joint #", max_length=30)
HEAT = text("Heat #", max_length=30)
J_AHEAD = text("Joint# Ahead", required=True, max_length=30)
J_BACK = text("Joint# Back", required=True, max_length=30)
J_AHEAD_OPT = text("Joint# Ahead", max_length=30)
J_BACK_OPT = text("Joint# Back", max_length=30)
H_AHEAD = text("Heat# Ahead", required=True, max_length=30)
H_BACK = text("Heat# Back", required=True, max_length=30)
STATION = text("Station", max_length=20)
COVER = num("Cover", 0, 200, 2)
DATE = date("Date")
COMMENTS = text("Comments", max_length=250)
SERIAL = text("Serial #", max_length=40)
MANUFACTURER = text("Manufacturer", max_length=60)
ANGLE = num("Crossing Angle", 0, 180, 1)
CLEARANCE = num("Clearance", 0, 500, 2)
OVER_UNDER = choice("Over/Under", ["Over", "Under", "Parallel"], other=False)
BEGIN_END = choice("Position", ["Begin", "End", "Point"], required=True, other=False)
METHOD = choice("Crossing Method", ["Open cut", "Conventional bore", "HDD", "Aerial", "Existing casing"])
CASED = choice("Cased", ["Yes", "No"], other=False)

P, L, A = "POINT", "LINE", "POLYGON"

GROUPS = [
    ("Welds & joints", "V-PIPE", "#8000FF", [
        ("WELD", "Weld (girth weld)", P, [
            J_AHEAD, J_BACK, H_AHEAD, H_BACK, text("Welder Initials", required=True, max_length=10), DATE, text("X-Ray #", required=True, max_length=30),
            choice("Weld Type", ["Mainline", "Tie-in", "Fabrication", "Repair", "Replacement (cut-out)", "Golden weld", "HDD string", "Bore string"], default="Mainline"),
            text("Weld Procedure", max_length=30),
            choice("NDE Method", ["Radiography (X-ray)", "Automated UT", "Manual UT", "Magnetic particle", "Dye penetrant", "Visual"], default="Radiography (X-ray)"),
            choice("NDE Result", ["Accept", "Repair", "Cut out", "Pending"], default="Pending", other=False),
            choice("Field Joint Coating", ["Heat-shrink sleeve", "Two-part epoxy", "FBE", "Tape", "Wax", "None"]),
            STATION, COVER, COMMENTS, photo(),
        ], "WELD"),
        ("LE", "Loose end", P, [JOINT, HEAT, choice("Open End", ["Upstream", "Downstream"], required=True, other=False),
                                choice("Status", ["Open", "Capped", "Night cap", "Welded later"], default="Capped"), DATE, STATION, COVER, COMMENTS, photo()], "LOOSE"),
        ("BEND", "Field or factory bend", P, [JOINT, HEAT,
                                             choice("Bend Type", ["Overbend", "Sag", "Side bend left", "Side bend right", "Combination"], required=True),
                                             choice("Technique", ["Field cold bend", "Induction bend", "Factory hot bend", "Segmented"], default="Field cold bend"),
                                             num("Horizontal Degrees", 0, 180, 2), num("Vertical Degrees", 0, 180, 2), num("Bend Radius", 0, 10000, 1),
                                             choice("Point On Bend", ["Begin", "Middle", "End"], default="Middle", other=False), STATION, COVER, COMMENTS, photo()], "BEND"),
        ("ELL", "Elbow", P, [J_BACK_OPT, J_AHEAD_OPT, HEAT, SIZE, WALL, GRADE, num("Degrees", 0, 180, 1),
                             choice("Radius", ["3R", "5R", "Long radius", "Short radius"]), choice("Direction", ["Overbend", "Sag", "Left", "Right", "Combination"]),
                             MANUFACTURER, STATION, COVER, COMMENTS, photo()], "FTNG"),
        ("TOP", "Top of pipe", P, [JOINT_OPT, COVER, STATION, COMMENTS], "TOP"),
        ("PCHG", "Pipe change (size, wall, grade or coating)", P, [J_BACK_OPT, J_AHEAD_OPT, text("Change", required=True, max_length=60), SIZE, WALL, GRADE, COATING, STATION, COVER, COMMENTS], "CHNG"),
        ("CAP", "End cap", P, [JOINT_OPT, HEAT, SIZE, choice("Cap Type", ["Weld cap", "Blind flange", "Night cap", "Plug"]), STATION, COVER, COMMENTS, photo()], "FTNG"),
        ("PCL", "Pipeline centerline", L, [text("Line ID", max_length=30), choice("Product", ["Natural gas", "Crude oil", "Refined products", "NGL", "CO2", "Hydrogen", "Water", "Produced water"]), SIZE, COMMENTS], "CNTR"),
        ("TALLY", "Tally record (template for the tally screen, not measured)", P, [
            text("Joint #", required=True, max_length=30), text("Pipe #", max_length=30), text("Heat #", required=True, max_length=30),
            num("Length", 0, 200, 2, required=True), SIZE, WALL, GRADE, COATING, SEAM, MANUFACTURER, text("Mill", max_length=60),
            text("Pipe Spec", max_length=30), COMMENTS, photo(),
        ], "TALY"),
    ]),
    ("Fittings & valves", "V-PIPE", "#B040FF", [
        ("VALVE", "Valve", P, [text("Valve ID", required=True, max_length=30), choice("Valve Type", ["Ball", "Gate", "Plug", "Check", "Butterfly", "Globe"], required=True),
                               choice("Function", ["Mainline block", "Blowdown", "Bypass", "Side tap", "Launcher/receiver", "Isolation", "Drain"]),
                               SIZE, PRESSURE_CLASS, choice("Operator", ["Manual lever", "Gear", "Gas-over-oil", "Electric", "Hydraulic"]),
                               SERIAL, MANUFACTURER, HEAT, J_BACK_OPT, J_AHEAD_OPT, choice("Normal Position", ["Open", "Closed"], other=False), STATION, COVER, COMMENTS, photo()], "VALV"),
        ("TEE", "Tee", P, [choice("Tee Type", ["Straight", "Reducing", "Barred", "Split (hot tap)"]), text("Run Size", max_length=10), text("Branch Size", max_length=10),
                           HEAT, GRADE, MANUFACTURER, J_BACK_OPT, J_AHEAD_OPT, STATION, COVER, COMMENTS, photo()], "FTNG"),
        ("RED", "Reducer", P, [choice("Reducer Type", ["Concentric", "Eccentric"]), text("Size In", max_length=10), text("Size Out", max_length=10),
                               HEAT, GRADE, J_BACK_OPT, J_AHEAD_OPT, STATION, COVER, COMMENTS], "FTNG"),
        ("FLG", "Flange", P, [choice("Flange Type", ["Weld neck", "Slip-on", "Blind", "Insulating", "Orifice"]), SIZE, PRESSURE_CLASS,
                              choice("Face", ["Raised face", "Ring joint", "Flat face"]), HEAT, STATION, COMMENTS, photo()], "FTNG"),
        ("INSJ", "Insulating joint or flange kit", P, [SIZE, PRESSURE_CLASS, SERIAL, MANUFACTURER, J_BACK_OPT, J_AHEAD_OPT, STATION, COVER, COMMENTS, photo()], "FTNG"),
        ("TAP", "Hot tap or branch connection", P, [text("Branch Size", max_length=10), choice("Tap Method", ["Hot tap", "Cold tap"]),
                                                    choice("Fitting", ["Weldolet", "Split tee", "Saddle", "Stopple fitting", "Threadolet"]), JOINT_OPT, STATION, COVER, COMMENTS, photo()], "FTNG"),
        ("SLV", "Sleeve or repair", P, [choice("Repair Type", ["Type A sleeve", "Type B sleeve", "Composite wrap", "Bolt-on clamp", "Pressure-containing pumpkin", "Recoat only"], required=True),
                                        num("Repair Length", 0, 100, 2), JOINT_OPT, text("Reason", max_length=100), DATE, STATION, COVER, COMMENTS, photo()], "REPR"),
        ("LR", "Launcher or receiver", P, [choice("Trap", ["Launcher", "Receiver"], required=True, other=False), SIZE, SERIAL, STATION, COMMENTS, photo()], "TRAP"),
        ("RISER", "Riser", P, [SIZE, COATING, choice("Shot On", ["Ground line", "Top of riser", "Flange"]), STATION, COMMENTS, photo()], "RISR"),
        ("CPLG", "Mechanical coupling", P, [choice("Coupling Type", ["Compression", "Bolted", "Insulating", "Expansion"]), SIZE, J_BACK_OPT, J_AHEAD_OPT, STATION, COVER, COMMENTS], "FTNG"),
    ]),
    ("Cathodic protection", "V-PIPE-CP", "#00A0A0", [
        ("TS", "CP test station", P, [choice("Station Type", ["Potential", "Bond", "Insulating joint", "Coupon", "Casing", "Foreign crossing", "AC mitigation"], required=True),
                                      text("Test Station ID", max_length=30), num("Wire Count", 1, 12, integer=True),
                                      text("Wire Colors", max_length=60), choice("Mount", ["Line marker post", "Flush box", "Above-grade box", "Post"]),
                                      num("On Potential (mV)", -5000, 5000, 0), num("Off Potential (mV)", -5000, 5000, 0), DATE, STATION, COMMENTS, photo()], "TEST"),
        ("TL", "Test lead connection on pipe", P, [choice("Wire Gauge", ["#14", "#12", "#10", "#8", "#6", "#4", "#2"]), text("Wire Color", max_length=20),
                                                  choice("Attachment", ["Exothermic (thermite) weld", "Pin brazed"]), JOINT_OPT, STATION, COVER, COMMENTS, photo()], "TEST"),
        ("ANODE", "Anode", P, [choice("Anode Type", ["Magnesium", "Zinc", "MMO", "Graphite", "Aluminum"], required=True), num("Anode Weight (lb)", 0, 1000, 1),
                               num("Quantity", 1, 1000, integer=True, default="1"), num("Depth", 0, 500, 2), num("Lead Length", 0, 1000, 1), DATE, STATION, COMMENTS], "ANOD"),
        ("ZRIB", "Zinc ribbon / AC mitigation", L, [num("Depth", 0, 50, 2), text("Ribbon Size", max_length=20), DATE, COMMENTS], "ACM"),
        ("GBED", "Ground bed", P, [choice("Ground Bed Type", ["Shallow horizontal", "Shallow vertical", "Deep well", "Distributed"]), num("Anodes", 1, 500, integer=True), num("Depth", 0, 1000, 1), DATE, COMMENTS], "GBED"),
        ("RECT", "Rectifier", P, [text("Rectifier ID", max_length=30), num("Rated Volts", 0, 500, 1), num("Rated Amps", 0, 1000, 1), MANUFACTURER, SERIAL, COMMENTS, photo()], "RECT"),
        ("BOND", "Bond", P, [choice("Bond Type", ["Direct", "Resistance", "Diode", "Decoupler"]), text("Bonded To", max_length=60), num("Resistance (ohm)", 0, 10000, 3), STATION, COMMENTS], "BOND"),
        ("COUP", "CP coupon", P, [text("Coupon ID", max_length=30), num("Coupon Area (sq in)", 0, 1000, 2), DATE, STATION, COMMENTS], "CPN"),
    ]),
    ("Trench & installation", "V-PIPE-INST", "#A0522D", [
        ("DOC", "Depth of cover", P, [num("Cover", 0, 200, 2, required=True), choice("Cover Method", ["Tape to top of pipe", "Probe", "Locator", "Computed from survey"], default="Tape to top of pipe"),
                                      JOINT_OPT, DATE, STATION, COMMENTS], "DOC"),
        ("BOD", "Bottom of ditch", P, [num("Ditch Width", 0, 100, 2), STATION, COMMENTS], "DTCH"),
        ("TRBK", "Trench breaker", P, [choice("Breaker Type", ["Sandbag", "Foam", "Clay plug", "Bentonite"], required=True), STATION, COMMENTS, photo()], "TRBK"),
        ("RKSH", "Rock shield or padding", L, [choice("Protection", ["Rock shield mesh", "Rock shield pad", "Sand padding", "Screened native padding", "Foam padding"]), COMMENTS], "PROT"),
        ("RKDT", "Rock ditch", L, [choice("Removal", ["Rippable", "Blasted", "Hammered"]), COMMENTS], "ROCK"),
        ("WTS", "Pipe weights / buoyancy control", P, [choice("Weight Type", ["Saddle bags", "Concrete set-on", "Bolt-on", "Screw anchors", "Concrete coating"], required=True),
                                                       num("Quantity", 1, 1000, integer=True), num("Weight Each (lb)", 0, 100000, 0), num("Spacing", 0, 1000, 1), BEGIN_END, STATION, COMMENTS], "BUOY"),
        ("CWC", "Concrete weight coating", L, [num("Coating Thickness (in)", 0, 12, 2), COMMENTS], "BUOY"),
        ("WTAPE", "Warning tape", L, [num("Depth", 0, 20, 2), choice("Tape Color", ["Yellow", "Red", "Orange", "Blue", "Green"], default="Yellow"), COMMENTS], "TAPE"),
        ("BORE", "Conventional bore", P, [choice("Bore Point", ["Entry pit", "Exit pit", "Begin", "End"], required=True), choice("Bore Type", ["Bore and jack", "Auger bore", "Slick bore", "Pipe ram"]),
                                          CASED, num("Bore Length", 0, 5000, 1), STATION, COMMENTS, photo()], "BORE"),
        ("HDD", "Horizontal directional drill", P, [choice("HDD Point", ["Entry", "Exit", "Tracking shot", "Pullback head"], required=True), num("Entry/Exit Angle", 0, 90, 1),
                                                   num("Depth", 0, 500, 2), text("Drill Contractor", max_length=60), choice("Tracking", ["Walkover", "Wireline", "Gyro", "Magnetic"]), STATION, COMMENTS, photo()], "HDD"),
        ("HDDL", "HDD drill path", L, [text("Drill Name", max_length=30), COMMENTS], "HDD"),
        ("CASE", "Casing end", P, [BEGIN_END, SIZE, WALL, choice("Casing Material", ["Steel", "Concrete", "HDPE", "PVC"]), num("Vents", 0, 4, integer=True),
                                   choice("End Seals", ["Yes", "No"], other=False), choice("Insulators", ["Yes", "No"], other=False), STATION, COVER, COMMENTS, photo()], "CASE"),
        ("CVNT", "Casing vent", P, [text("Vent Size", max_length=10), choice("Marker On Vent", ["Yes", "No"], other=False), STATION, COMMENTS, photo()], "CASE"),
        ("DTILE", "Drain tile", P, [num("Tile Size (in)", 0, 60, 0), choice("Tile Material", ["Clay", "PVC", "Corrugated plastic", "Concrete"]),
                                    choice("Damaged", ["No", "Yes, repaired", "Yes, not repaired"], default="No", other=False), OWNER, COVER, STATION, COMMENTS, photo()], "TILE"),
        ("ERC", "Erosion control", L, [choice("Control Type", ["Slope breaker", "Water bar", "Silt fence", "Straw wattle", "Erosion matting", "Rock check"], required=True), COMMENTS], "EROS"),
        ("ROW", "Right-of-way limits", L, [choice("Limit", ["Permanent easement", "Temporary workspace", "Additional temporary workspace", "Access road"], required=True), num("Width", 0, 1000, 1), COMMENTS], "ROW"),
        ("FGR", "Final grade after restoration", P, [STATION, COMMENTS], "GRAD"),
    ]),
    ("Crossings", "V-PIPE-XING", "#FF6000", [
        ("XPL", "Foreign pipeline crossing", P, [text("Owner", required=True, max_length=60), choice("Product", ["Natural gas", "Crude oil", "Refined products", "NGL", "Water", "Unknown"]),
                                                text("Foreign Size", max_length=10), CLEARANCE, OVER_UNDER, ANGLE, text("One-Call Ticket", max_length=30), DATE, STATION, COMMENTS, photo()], "FRGN"),
        ("XUT", "Utility crossing", P, [choice("Utility", ["Electric", "Fiber optic", "Telephone", "Cable TV", "Water", "Sanitary sewer", "Storm sewer", "Gas distribution", "Unknown"], required=True),
                                       OWNER, text("Foreign Size", max_length=10), CLEARANCE, OVER_UNDER, ANGLE, text("One-Call Ticket", max_length=30), STATION, COMMENTS, photo()], "UTIL"),
        ("XRD", "Road crossing", P, [text("Road Name", max_length=60), choice("Surface", ["Asphalt", "Concrete", "Gravel", "Dirt"]), METHOD, CASED, num("Road Width", 0, 500, 1), ANGLE, BEGIN_END, STATION, COMMENTS, photo()], "ROAD"),
        ("XRR", "Railroad crossing", P, [text("Railroad", max_length=60), num("Tracks", 1, 20, integer=True), METHOD, CASED, ANGLE, BEGIN_END, STATION, COMMENTS, photo()], "RAIL"),
        ("XWC", "Watercourse crossing", P, [text("Name", max_length=60), choice("Water Type", ["River", "Creek", "Ditch", "Canal", "Wetland", "Pond"]), METHOD,
                                          num("Width", 0, 5000, 1), num("Water Depth", 0, 200, 2), ANGLE, BEGIN_END, STATION, COMMENTS, photo()], "WATR"),
        ("XOH", "Overhead power crossing", P, [OWNER, choice("Voltage", ["Distribution", "Transmission", "Unknown"]), num("Wire Height", 0, 500, 1), text("Pole/Tower #", max_length=30), ANGLE, STATION, COMMENTS], "OHE"),
        ("XFN", "Fence crossing", P, [choice("Fence Type", ["Barbed wire", "Woven wire", "Chain link", "Wood", "Electric", "Pipe rail"]), choice("Gate Installed", ["Yes", "No"], other=False), OWNER, STATION, COMMENTS], "FENC"),
    ]),
    ("Markers & reference", "V-PIPE-MRKR", "#FF00FF", [
        ("PLM", "Pipeline marker", P, [choice("Marker Type", ["Line marker post", "Aerial marker", "Casing vent marker", "Test station marker", "Warning sign"], required=True),
                                      text("Marker #", max_length=30), num("Distance To CL", 0, 500, 2), text("Legend / Phone", max_length=80), STATION, CONDITION, photo()], "MRKR"),
        ("MPST", "Mile post", P, [num("Mile Post", 0, 100000, 2, required=True), STATION, photo()], "MRKR"),
        ("AGM", "Above-ground marker (ILI reference)", P, [text("AGM ID", required=True, max_length=30), choice("AGM Type", ["Magnetic", "Geophone", "Bench mark"]),
                                                         choice("Mark", ["Nail", "Rebar", "Paint", "Lath"]), STATION, COMMENTS, photo()], "AGM"),
        ("NG", "Natural ground (for cover)", P, [choice("Surface", ["Undisturbed", "Graded", "Restored", "Topsoil stripped"], default="Undisturbed")], "GRND"),
        ("PH", "Pothole / test hole", P, [text("Pothole ID", max_length=30), choice("Utility", ["Gas", "Oil", "Electric", "Fiber", "Water", "Sewer", "Unknown"]), num("Depth To Top", 0, 100, 2),
                                         choice("Verified", ["Yes", "No, not found"], other=False), OWNER, DATE, COMMENTS, photo()], "PH"),
    ]),
    ("Integrity & inspection", "V-PIPE-INTG", "#C00000", [
        ("ANOM", "Pipe anomaly", P, [choice("Anomaly", ["External corrosion", "Internal corrosion", "Dent", "Dent with metal loss", "Gouge", "Crack", "Coating damage",
                                                        "Lamination", "Weld anomaly", "Hard spot", "Other"], required=True),
                                    text("Clock Position", max_length=5), num("Axial Length (in)", 0, 1000, 2), num("Depth (% WT)", 0, 100, 1), text("ILI Feature ID", max_length=30),
                                    JOINT_OPT, num("Distance From Upstream Weld", 0, 200, 2), DATE, COMMENTS, photo(required=True)], "ANOM"),
        ("DIG", "Dig / bell hole limits", A, [text("Dig ID", required=True, max_length=30), choice("Purpose", ["ILI anomaly", "Direct examination", "Repair", "Tie-in", "Crossing", "Damage prevention"]), DATE, COMMENTS], "DIG"),
        ("CHOL", "Coating holiday", P, [num("Holiday Size (sq in)", 0, 10000, 1), choice("Repaired", ["Yes", "No"], other=False), choice("Repair Method", ["Patch stick", "Two-part epoxy", "Heat-shrink patch", "Tape"]), JOINT_OPT, STATION, COMMENTS, photo()], "COAT"),
        ("UTM", "Wall thickness reading (UT)", P, [num("Reading (in)", 0, 3, 3, required=True), text("Clock Position", max_length=5), JOINT_OPT, DATE, COMMENTS], "UT"),
        ("PTEST", "Pressure test section limit", P, [text("Test Section", required=True, max_length=30), choice("Test Medium", ["Water", "Air", "Nitrogen", "Natural gas"]),
                                                    num("Test Pressure (psig)", 0, 20000, 0), num("Duration (h)", 0, 100, 1), BEGIN_END, DATE, STATION, COMMENTS], "TEST"),
        ("EXPO", "Exposure or span", P, [choice("Exposure", ["Erosion", "Free span", "Bridge attachment", "Above ground by design"], required=True), num("Exposed Length", 0, 5000, 1),
                                        num("Span Height", 0, 200, 2), BEGIN_END, STATION, COMMENTS, photo()], "EXPO"),
    ]),
]

# Reference and topo codes a pipeline crew also shoots, taken from OpenSurvey Standard.
FROM_STANDARD = ["CP", "BM", "CHK", "BASE", "IPF", "IRF", "SEC", "GND", "SPOT", "TOS", "TOE", "GB", "BRK", "EOW", "CRK", "TOB", "TOEB",
                 "OHW", "DTCH", "WETL", "CULV", "FNC", "GATE", "CL", "EOP", "EOR", "RR", "WDS", "BLDG", "PP", "OHE", "PL"]


def build():
    codes, seen = [], set()
    reserved = set(CONTROL.values())
    for group, prefix, color, rows in GROUPS:
        for code, desc, typ, attrs, minor in rows:
            assert code.isalpha() and code.isupper() and code not in reserved and code not in seen, code
            names = [x["name"].lower() for x in attrs]
            assert len(names) == len(set(names)), f"{code}: repeated attribute"
            seen.add(code)
            codes.append({"code": code, "description": desc, "group": group, "type": typ, "layer": f"{prefix}-{minor}", "color": color, "attributes": attrs})
    std = {c["code"]: c for c in build_standard()["codes"]}
    for code in FROM_STANDARD:
        if code in seen:
            continue
        c = dict(std[code])
        c["group"] = "Topography & reference"
        codes.append(c)
        seen.add(code)
    return {"format": "opensurvey-feature-library", "version": 1, "name": "OpenSurvey Pipeline", "control": CONTROL, "codes": codes}


def main():
    root = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
    out = os.path.join(root, "app", "src", "main", "assets", "libraries", "OpenSurvey_Pipeline.json")
    lib = build()
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        json.dump(lib, f, indent=2, ensure_ascii=False)
        f.write("\n")
    n = sum(len(c["attributes"]) for c in lib["codes"])
    print(f"{out}: {len(lib['codes'])} codes, {n} attributes", file=sys.stderr)


if __name__ == "__main__":
    main()
