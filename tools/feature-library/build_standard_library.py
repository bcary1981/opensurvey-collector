#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Brandon Cary
# SPDX-License-Identifier: Apache-2.0
"""
Builds the "OpenSurvey Standard" feature library that ships with the app.

    python3 tools/feature-library/build_standard_library.py

writes app/src/main/assets/libraries/OpenSurvey_Standard.json (our own JSON library format,
see core-codes LibraryFiles). Edit the tables here, not the JSON.

Conventions
- Codes are short, letters only (a trailing number is the line's string number: EOP1, EOP2).
- Codes never use a control word: ST END CLO POC PT POL MP PI.
- Every line and polygon code takes all control words (docs/linework-codes.md).
- Layers follow a discipline-major-minor pattern: V-ROAD-EOP, V-WATR-VALV, ...
- Lengths are in the job's unit; pipe sizes are nominal inches, as utilities record them.
"""
import json
import os
import sys

CONTROL = {"start": "ST", "end": "END", "close": "CLO", "arcStart": "POC", "arcEnd": "PT",
           "pointOnLine": "POL", "midCurve": "MP", "pi": "PI"}

# --- attribute builders ------------------------------------------------------------------

def text(name, required=False, max_length=60, default=None):
    a = {"name": name, "kind": "text", "maxLength": max_length, "required": required}
    if default is not None:
        a["default"] = default
    return a

def num(name, lo=None, hi=None, decimals=2, integer=False, required=False, default=None):
    a = {"name": name, "kind": "number", "min": lo, "max": hi,
         "decimals": 0 if integer else decimals, "integer": integer, "required": required}
    if default is not None:
        a["default"] = default
    return a

def choice(name, options, required=False, default=None, other=True):
    a = {"name": name, "kind": "choice", "options": options, "allowOther": other, "required": required}
    if default is not None:
        a["default"] = default
    return a

def date(name, required=False):
    return {"name": name, "kind": "date", "required": required}

def photo(name="Photo", required=False):
    return {"name": name, "kind": "photo", "required": required}

# Reused attribute sets.
CONDITION = choice("Condition", ["Good", "Fair", "Poor", "Damaged", "Destroyed"], default="Good")
FOUND_SET = choice("Status", ["Found", "Set", "Reset", "Searched, not found"], required=True)
NOTES = text("Notes", max_length=200)
OWNER = text("Owner")
PIPE_SIZES = ['1/2"', '3/4"', '1"', '1-1/4"', '1-1/2"', '2"', '3"', '4"', '6"', '8"', '10"', '12"', '15"', '16"',
              '18"', '20"', '21"', '24"', '27"', '30"', '36"', '42"', '48"', '54"', '60"', '72"']
PIPE_SIZE = choice("Size", PIPE_SIZES)
DEPTH = num("Depth", 0, 200)
WATER_PIPE = choice("Material", ["PVC", "C900 PVC", "HDPE", "Ductile iron", "Cast iron", "Copper", "Steel", "Asbestos cement", "Unknown"])
SEWER_PIPE = choice("Material", ["PVC", "SDR35 PVC", "Vitrified clay", "Concrete", "RCP", "HDPE", "Ductile iron", "Cast iron", "Brick", "Unknown"])
STORM_PIPE = choice("Material", ["RCP", "CMP", "HDPE", "PVC", "Concrete box", "Corrugated aluminum", "Clay", "Unknown"])
PIPE_SHAPE = choice("Shape", ["Round", "Elliptical", "Arch", "Box"], default="Round")
STRUCT_MAT = choice("Material", ["Concrete", "Precast concrete", "Brick", "Block", "Steel", "Plastic", "Fiberglass"])
LID = choice("Lid", ["Round", "Square", "Rectangular", "Grate"], default="Round")
RIM = num("Rim elevation", -1000, 30000, 3)
INV_IN = num("Invert in", -1000, 30000, 3)
INV_OUT = num("Invert out", -1000, 30000, 3)
SUMP = num("Sump depth", 0, 100)
PIPES_IN = num("Pipes in", 0, 12, integer=True)
SURFACE = choice("Surface", ["Asphalt", "Concrete", "Gravel", "Dirt", "Chip seal", "Brick", "Pavers"], default="Asphalt")
MONUMENT = choice("Monument", ["Iron rod", "Iron pipe", "Rebar w/ cap", "Brass disk", "Aluminum cap", "Concrete monument",
                              "Stone", "Mag nail", "PK nail", "Drill hole", "Chiseled X", "Wood hub", "Other"])
CAP = text("Cap / stamping", max_length=80)
FENCE_TYPE = choice("Type", ["Chain link", "Wood privacy", "Split rail", "Barbed wire", "Woven wire", "Electric", "Vinyl",
                             "Wrought iron", "Block", "Pipe rail", "Silt fence", "Construction"], default="Chain link")
HEIGHT = num("Height", 0, 500)
WIDTH = num("Width", 0, 500)
VOLTAGE = choice("Voltage", ["Secondary (<600 V)", "Distribution (4–35 kV)", "Sub-transmission (35–69 kV)",
                             "Transmission (>69 kV)", "Unknown"], default="Unknown")
PRODUCT = choice("Product", ["Natural gas", "Crude oil", "Refined products", "NGL", "CO2", "Hydrogen", "Water", "Produced water", "Other"], required=True)
COATING = choice("Coating", ["FBE", "Coal tar", "Asphalt enamel", "Tape wrap", "Wax", "Polyethylene", "Bare", "Unknown"])
LOCATE = choice("Located by", ["Exposed / visual", "Electronic locator", "Probe", "GPR", "Records", "Paint marks"], default="Electronic locator")
WATER_LEVEL = choice("Water level", ["Normal", "Low", "High", "Flood"], default="Normal")

# --- the library ---------------------------------------------------------------------------
# Each group: (group name, layer prefix, colour, [ (code, description, type, attributes, layer minor) ])
P, L, A = "POINT", "LINE", "POLYGON"

GROUPS = [
    ("Control & monuments", "V-CTRL", "#FF00FF", [
        ("CP", "Control point", P, [MONUMENT, FOUND_SET, CAP, CONDITION, photo()], "CTRL"),
        ("BM", "Benchmark", P, [MONUMENT, CAP, text("Datum", default="NAVD88"), num("Published elevation", -1000, 30000, 3), photo()], "BM"),
        ("TBM", "Temporary benchmark", P, [MONUMENT, text("Description", max_length=120), photo()], "BM"),
        ("GCP", "Aerial ground control target", P, [choice("Target", ["Painted X", "Panel", "Checkerboard", "L-shape"]), text("Target ID"), photo()], "GCP"),
        ("CHK", "Check shot on control", P, [text("Control point checked", required=True), NOTES], "CHK"),
        ("BASE", "GNSS base setup", P, [num("Antenna height", 0, 10, 3, required=True), text("Receiver"), date("Date")], "BASE"),
        ("NGS", "Geodetic mark (published)", P, [text("PID", required=True), CAP, CONDITION, photo()], "NGS"),
        ("AZMK", "Azimuth mark", P, [CAP, CONDITION], "AZMK"),
        ("RM", "Reference monument", P, [MONUMENT, CAP, text("References")], "RM"),
        ("IPF", "Iron pipe found", P, [choice("Size", ['1/2"', '3/4"', '1"', '1-1/4"', '1-1/2"', '2"']), choice("Top", ["Open", "Crimped", "Capped", "Plugged"]), CAP, CONDITION, photo()], "MON"),
        ("IPS", "Iron pipe set", P, [choice("Size", ['1/2"', '3/4"', '1"']), CAP], "MON"),
        ("IRF", "Iron rod / rebar found", P, [choice("Size", ['#3 (3/8")', '#4 (1/2")', '#5 (5/8")', '#6 (3/4")']), CAP, CONDITION, photo()], "MON"),
        ("IRS", "Iron rod / rebar set", P, [choice("Size", ['#4 (1/2")', '#5 (5/8")', '#6 (3/4")'], default='#5 (5/8")'), num("Length", 0, 10), CAP], "MON"),
        ("CMF", "Concrete monument found", P, [CAP, CONDITION, photo()], "MON"),
        ("CMS", "Concrete monument set", P, [CAP], "MON"),
        ("BDF", "Brass / aluminum disk found", P, [CAP, choice("Set in", ["Concrete", "Rock", "Structure", "Curb", "Other"]), CONDITION, photo()], "MON"),
        ("MAGF", "Mag / PK nail found", P, [choice("Type", ["Mag nail", "PK nail", "Nail & shiner", "Spike"]), CAP], "MON"),
        ("MAGS", "Mag / PK nail set", P, [choice("Type", ["Mag nail", "PK nail", "Nail & shiner", "Spike"]), CAP], "MON"),
        ("XF", "Chiseled X / drill hole found", P, [choice("Mark", ["Chiseled X", "Drill hole", "Punch mark"]), CONDITION], "MON"),
        ("XS", "Chiseled X / drill hole set", P, [choice("Mark", ["Chiseled X", "Drill hole", "Punch mark"])], "MON"),
        ("SEC", "Section / PLSS corner", P, [choice("Corner", ["Section", "Quarter", "Sixteenth", "Meander", "Closing", "Township"], required=True), MONUMENT, FOUND_SET, CAP, photo()], "PLSS"),
        ("WC", "Witness corner", P, [MONUMENT, text("Witnesses corner"), num("Distance to corner", 0, 1000)], "PLSS"),
        ("BT", "Bearing tree", P, [text("Species"), num("DBH (in)", 0, 200, 0), text("Scribe")], "PLSS"),
        ("SRCH", "Searched, nothing found", P, [text("Searched for"), choice("Method", ["Metal detector", "Probe", "Dig", "Visual"]), NOTES], "SRCH"),
    ]),
    ("Boundary & right of way", "V-BNDY", "#FF0000", [
        ("PL", "Property line", L, [text("Deed / plat reference")], "PROP"),
        ("ROW", "Right-of-way line", L, [text("Road / authority"), WIDTH], "ROW"),
        ("EASE", "Easement line", L, [choice("Easement", ["Utility", "Drainage", "Access", "Pipeline", "Conservation", "Sight", "Other"]), WIDTH, text("Instrument")], "ESMT"),
        ("SETB", "Building setback line", L, [num("Setback", 0, 1000)], "SETB"),
        ("LOT", "Lot line", L, [text("Lot / block")], "LOT"),
        ("SECL", "Section line", L, [], "PLSS"),
        ("QSL", "Quarter-section line", L, [], "PLSS"),
        ("MNDR", "Meander line", L, [], "PLSS"),
        ("JURL", "Jurisdiction / city limit line", L, [text("Jurisdiction")], "JURS"),
        ("OCC", "Line of occupation", L, [choice("Evidence", ["Fence", "Wall", "Hedge", "Mow line", "Building", "Other"]), NOTES], "OCC"),
        ("ENCR", "Encroachment", P, [text("Encroaching object"), num("Distance over line", 0, 1000), photo()], "ENCR"),
    ]),
    ("Roads & transportation", "V-ROAD", "#FFFFFF", [
        ("CL", "Centerline of road", L, [text("Road name"), SURFACE], "CNTR"),
        ("CLC", "Crown line", L, [], "CRWN"),
        ("EOP", "Edge of pavement", L, [SURFACE], "EOP"),
        ("EOR", "Edge of road (unpaved)", L, [choice("Surface", ["Gravel", "Dirt", "Grass"], default="Gravel")], "EOR"),
        ("EOS", "Edge of shoulder", L, [choice("Surface", ["Asphalt", "Gravel", "Grass", "Dirt"], default="Gravel")], "SHLD"),
        ("TC", "Top of curb", L, [choice("Curb", ["Vertical", "Rolled", "Mountable", "Curb & gutter", "Valley gutter", "Extruded"], default="Curb & gutter"), num("Curb height", 0, 3)], "CURB"),
        ("BC", "Back of curb", L, [], "CURB"),
        ("FL", "Flowline / gutter line", L, [], "GUTR"),
        ("LIP", "Lip of gutter", L, [], "GUTR"),
        ("SW", "Edge of sidewalk", L, [choice("Material", ["Concrete", "Asphalt", "Pavers", "Brick", "Gravel"], default="Concrete"), WIDTH], "WALK"),
        ("DW", "Edge of driveway", L, [SURFACE], "DRIV"),
        ("PKG", "Edge of parking lot", L, [SURFACE], "PKNG"),
        ("STRP", "Pavement striping", L, [choice("Color", ["White", "Yellow", "Blue", "Red"], default="White"), choice("Pattern", ["Solid", "Dashed", "Double solid", "Solid + dashed", "Dotted"], default="Solid")], "STRP"),
        ("STALL", "Parking stall line", L, [choice("Stall", ["Standard", "Accessible", "Compact", "EV", "Loading"], default="Standard")], "STRP"),
        ("STOPB", "Stop bar", L, [], "STRP"),
        ("XWLK", "Crosswalk", A, [choice("Style", ["Ladder", "Parallel lines", "Continental", "Textured"])], "STRP"),
        ("ARRW", "Pavement arrow / legend", P, [text("Legend"), num("Rotation", 0, 360, 1)], "STRP"),
        ("MED", "Edge of median", L, [choice("Surface", ["Concrete", "Grass", "Landscaped", "Gravel"])], "MEDN"),
        ("ISL", "Traffic island", A, [], "MEDN"),
        ("ADA", "Curb ramp (ADA)", A, [choice("Detectable warning", ["Yes", "No"], default="Yes"), num("Running slope %", 0, 30, 1), num("Cross slope %", 0, 10, 1), photo()], "RAMP"),
        ("TDW", "Truncated domes", A, [], "RAMP"),
        ("GR", "Guardrail", L, [choice("Type", ["W-beam", "Thrie beam", "Cable", "Box beam", "Timber"], default="W-beam"), HEIGHT, CONDITION], "GRDR"),
        ("GREND", "Guardrail end treatment", P, [choice("Type", ["Turned down", "Flared", "Energy absorbing", "Buried"])], "GRDR"),
        ("BARR", "Concrete barrier", L, [choice("Profile", ["F-shape", "Single slope", "Vertical", "Jersey"]), HEIGHT], "BARR"),
        ("SIGN", "Sign", P, [choice("Sign", ["Stop", "Yield", "Speed limit", "Warning", "Street name", "No parking", "Regulatory", "Guide", "Other"], required=True), text("Legend"), num("Posts", 1, 4, integer=True, default="1"), choice("Post", ["U-channel", "Square tube", "Wood", "Round pipe"]), CONDITION, photo()], "SIGN"),
        ("MBOX", "Mailbox", P, [text("Address")], "MISC"),
        ("BOL", "Bollard", P, [choice("Type", ["Fixed", "Removable", "Lighted", "Flexible"]), HEIGHT], "BOLL"),
        ("WSTP", "Wheel stop", P, [], "PKNG"),
        ("SBMP", "Speed hump", L, [], "TRFC"),
        ("TSIG", "Traffic signal pole", P, [choice("Pole", ["Mast arm", "Strain pole", "Pedestal"]), num("Mast arm length", 0, 100)], "TRFC"),
        ("TCAB", "Traffic signal cabinet", P, [], "TRFC"),
        ("PBTN", "Pedestrian push button", P, [], "TRFC"),
        ("TLOOP", "Detector loop", A, [], "TRFC"),
        ("TPB", "Traffic pull box", P, [LID], "TRFC"),
        ("CGRD", "Cattle guard", L, [WIDTH], "MISC"),
        ("RR", "Railroad rail", L, [choice("Track", ["Mainline", "Siding", "Spur", "Abandoned"])], "RAIL"),
        ("RRCL", "Railroad centerline", L, [text("Railroad"), text("Milepost")], "RAIL"),
        ("RRXG", "Railroad crossing signal / gate", P, [text("DOT crossing no.")], "RAIL"),
        ("BRDK", "Bridge deck edge", L, [text("Bridge no.")], "BRDG"),
        ("ABUT", "Bridge abutment", L, [], "BRDG"),
        ("PIER", "Bridge pier", P, [], "BRDG"),
        ("TRL", "Edge of trail / path", L, [choice("Surface", ["Asphalt", "Concrete", "Crushed rock", "Dirt", "Boardwalk"])], "TRAL"),
        ("TRLC", "Trail centerline", L, [], "TRAL"),
    ]),
    ("Water features & drainage", "V-HYDR", "#00BFFF", [
        ("EOW", "Edge of water", L, [WATER_LEVEL, date("Observed")], "EOW"),
        ("CRK", "Creek / stream centerline", L, [text("Name"), choice("Flow", ["Perennial", "Intermittent", "Ephemeral"])], "STRM"),
        ("THAL", "Thalweg", L, [], "STRM"),
        ("TOB", "Top of bank", L, [choice("Bank", ["Left", "Right"])], "BANK"),
        ("TOEB", "Toe of bank", L, [choice("Bank", ["Left", "Right"])], "BANK"),
        ("OHW", "Ordinary high water", L, [choice("Indicator", ["Debris line", "Scour", "Vegetation change", "Stain line", "Other"]), photo()], "OHW"),
        ("DTCH", "Ditch flowline", L, [choice("Lining", ["Grass", "Earth", "Riprap", "Concrete", "Gravel"])], "DTCH"),
        ("DTOP", "Ditch top", L, [], "DTCH"),
        ("SWAL", "Swale flowline", L, [], "SWAL"),
        ("WETL", "Wetland boundary", L, [text("Delineated by"), date("Delineated")], "WETL"),
        ("WFLG", "Wetland flag", P, [text("Flag ID", required=True), text("Delineated by")], "WETL"),
        ("CULV", "Culvert", L, [STORM_PIPE, PIPE_SIZE, PIPE_SHAPE, num("Span", 0, 50), num("Rise", 0, 50), CONDITION], "CULV"),
        ("CULE", "Culvert end", P, [choice("End", ["Projecting", "Headwall", "Flared end section", "Mitered", "Wingwall"]), num("Invert", -1000, 30000, 3), PIPE_SIZE, STORM_PIPE, photo()], "CULV"),
        ("HDWL", "Headwall / wingwall", L, [STRUCT_MAT], "CULV"),
        ("RIP", "Riprap", A, [choice("Class", ["Class I", "Class II", "Class III", "Class IV", "Gabion"])], "RIP"),
        ("POND", "Edge of pond / basin", A, [choice("Use", ["Retention", "Detention", "Natural", "Stock pond"]), WATER_LEVEL], "POND"),
        ("SPWY", "Spillway", L, [STRUCT_MAT], "POND"),
        ("WEIR", "Weir / outlet structure", P, [num("Crest elevation", -1000, 30000, 3), STRUCT_MAT], "POND"),
        ("DAM", "Dam / embankment crest", L, [], "POND"),
        ("HWM", "High water mark", P, [text("Event"), date("Date"), choice("Quality", ["Excellent", "Good", "Fair", "Poor"]), photo()], "HWM"),
        ("BFE", "Base flood elevation reference", P, [num("BFE", -1000, 30000, 2), text("FIRM panel")], "FLD"),
        ("FLDZ", "Flood zone line", L, [text("Zone")], "FLD"),
        ("SPRG", "Spring / seep", P, [], "SPRG"),
        ("WGAG", "Staff gauge", P, [num("Gauge reading", -100, 1000, 2), date("Read on")], "GAGE"),
        ("XSEC", "Channel cross-section shot", P, [text("Section ID", required=True), choice("Position", ["LTOB", "LEW", "Channel", "Thalweg", "REW", "RTOB", "Overbank"])], "XSEC"),
        ("BAR", "Gravel / sand bar", A, [], "STRM"),
        ("WTRL", "Water surface elevation", P, [date("Observed")], "WSE"),
    ]),
    ("Topography & terrain", "V-TOPO", "#A0522D", [
        ("GND", "Ground shot", P, [], "GRND"),
        ("SPOT", "Spot elevation", P, [], "SPOT"),
        ("TOS", "Top of slope", L, [], "SLOP"),
        ("TOE", "Toe of slope", L, [], "SLOP"),
        ("GB", "Grade break", L, [], "BRKL"),
        ("BRK", "Breakline", L, [], "BRKL"),
        ("RDG", "Ridge line", L, [], "BRKL"),
        ("VLY", "Valley line", L, [], "BRKL"),
        ("BERM", "Berm", L, [], "BERM"),
        ("SCRP", "Scarp / slide edge", L, [photo()], "SLOP"),
        ("ROCK", "Rock outcrop", A, [], "ROCK"),
        ("BLDR", "Boulder", P, [num("Size", 0, 100)], "ROCK"),
        ("STKP", "Stockpile toe", A, [choice("Material", ["Topsoil", "Fill", "Aggregate", "Sand", "Spoil", "Other"])], "STKP"),
        ("PIT", "Pit / excavation edge", A, [], "EXCV"),
        ("SINK", "Sinkhole / depression", A, [], "EXCV"),
        ("OBSC", "Area not surveyed / obscured", A, [NOTES], "OBSC"),
        ("NG", "Natural ground (as-built)", P, [], "ASBL"),
        ("SG", "Subgrade", P, [], "ASBL"),
        ("AGB", "Top of aggregate base", P, [], "ASBL"),
        ("FG", "Finished grade", P, [], "ASBL"),
        ("TOW", "Top of wall", L, [choice("Wall", ["Retaining", "Gravity", "MSE", "Sheet pile", "Timber", "Gabion", "Boulder"]), STRUCT_MAT], "WALL"),
        ("BOW", "Bottom of wall", L, [], "WALL"),
    ]),
    ("Structures & site", "V-BLDG", "#FFD700", [
        ("BLDG", "Building", A, [choice("Use", ["Residential", "Commercial", "Industrial", "Garage", "Shed", "Barn", "Church", "School", "Other"]), num("Stories", 1, 200, integer=True), choice("Exterior", ["Siding", "Brick", "Stone", "Stucco", "Metal", "Block", "Wood"]), text("Address")], "OTLN"),
        ("BLDC", "Building corner", P, [], "OTLN"),
        ("FFE", "Finished floor elevation", P, [choice("Taken at", ["Door threshold", "Floor", "Slab edge", "Garage floor"], default="Door threshold")], "FFE"),
        ("GFE", "Garage floor elevation", P, [], "FFE"),
        ("LAG", "Lowest adjacent grade", P, [], "FFE"),
        ("HAG", "Highest adjacent grade", P, [], "FFE"),
        ("DOOR", "Door / entrance", P, [choice("Type", ["Main", "Side", "Overhead", "Emergency"])], "DOOR"),
        ("OVHG", "Roof overhang / eave", L, [], "OVHG"),
        ("PRCH", "Porch / stoop", A, [STRUCT_MAT], "PRCH"),
        ("DECK", "Deck", A, [choice("Material", ["Wood", "Composite", "Concrete"])], "DECK"),
        ("PATIO", "Patio", A, [choice("Material", ["Concrete", "Pavers", "Flagstone", "Brick"])], "PATO"),
        ("SLAB", "Concrete slab / pad", A, [], "SLAB"),
        ("FDN", "Foundation", A, [], "FDN"),
        ("WALL", "Freestanding wall", L, [STRUCT_MAT, HEIGHT], "WALL"),
        ("COL", "Column / pillar", P, [STRUCT_MAT], "COL"),
        ("CNPY", "Canopy", A, [], "CNPY"),
        ("CRPT", "Carport", A, [], "CNPY"),
        ("STEP", "Steps", A, [num("Risers", 1, 100, integer=True)], "STEP"),
        ("RAMP", "Ramp", A, [num("Slope %", 0, 30, 1)], "RAMP"),
        ("POOL", "Pool edge", A, [choice("Type", ["In-ground", "Above-ground", "Spa"])], "POOL"),
        ("TANK", "Above-ground tank", P, [text("Contents"), num("Capacity", 0, 10000000, 0)], "TANK"),
        ("TOWR", "Tower", P, [choice("Type", ["Water", "Radio", "Observation", "Windmill"]), HEIGHT], "TOWR"),
        ("SILO", "Silo / bin", P, [num("Diameter", 0, 200)], "TANK"),
        ("FLGP", "Flagpole", P, [HEIGHT], "SITE"),
        ("BNCH", "Bench", P, [], "SITE"),
        ("PLAY", "Playground equipment", A, [], "SITE"),
        ("MSGN", "Monument / entry sign", P, [text("Legend")], "SITE"),
        ("DMPS", "Dumpster pad", A, [], "SITE"),
        ("GRAV", "Grave / headstone", P, [text("Inscription", max_length=120)], "CMTY"),
    ]),
    ("Fences & gates", "V-FENC", "#C0C0C0", [
        ("FNC", "Fence", L, [FENCE_TYPE, HEIGHT, CONDITION], "FENC"),
        ("FCP", "Fence corner post", P, [choice("Post", ["Wood", "Steel", "Concrete", "Pipe", "T-post"])], "FENC"),
        ("GATE", "Gate", P, [choice("Type", ["Swing", "Double swing", "Sliding", "Pipe", "Pedestrian", "Cattle panel"]), WIDTH], "GATE"),
        ("HDG", "Hedge row", L, [HEIGHT], "HEDG"),
        ("SILT", "Silt fence / erosion control", L, [choice("Type", ["Silt fence", "Wattle", "Rock check", "Inlet protection"])], "EROS"),
    ]),
    ("Vegetation", "V-VEG", "#00A000", [
        ("TREE", "Tree", P, [text("Species"), choice("Kind", ["Deciduous", "Evergreen", "Palm", "Unknown"], default="Deciduous"),
                             num("DBH (in)", 0, 400, 0, required=True), num("Canopy diameter", 0, 400, 0), num("Tree height", 0, 400, 0),
                             CONDITION, choice("Protected", ["No", "Yes", "Unknown"], default="No"), photo()], "TREE"),
        ("TCL", "Tree cluster", A, [text("Species"), num("Count", 1, 10000, integer=True)], "TREE"),
        ("STMP", "Stump", P, [num("Diameter (in)", 0, 400, 0)], "TREE"),
        ("SHRB", "Shrub / bush", P, [text("Species"), num("Spread", 0, 100)], "SHRB"),
        ("TL", "Tree line / drip line", L, [], "TREE"),
        ("WDS", "Edge of woods", L, [], "WOOD"),
        ("LSCP", "Edge of landscaping", L, [choice("Material", ["Mulch", "Rock", "Grass", "Ground cover"])], "LSCP"),
        ("BED", "Planting bed", A, [], "LSCP"),
        ("PLNT", "Planter", A, [STRUCT_MAT], "LSCP"),
        ("CROP", "Crop / field line", L, [text("Crop")], "FARM"),
        ("MOW", "Mow line", L, [], "LSCP"),
    ]),
    ("Water utilities", "V-WATR", "#0000FF", [
        ("WL", "Water line", L, [WATER_PIPE, PIPE_SIZE, DEPTH, LOCATE, OWNER], "MAIN"),
        ("WSL", "Water service line", L, [WATER_PIPE, PIPE_SIZE], "SERV"),
        ("WV", "Water valve", P, [PIPE_SIZE, choice("Valve", ["Gate", "Butterfly", "Ball", "Air release", "Blow-off"], default="Gate"),
                                  choice("Position", ["Open", "Closed", "Unknown"], default="Unknown"), num("Depth to nut", 0, 50), photo()], "VALV"),
        ("FH", "Fire hydrant", P, [text("Make"), num("Ports", 1, 4, integer=True, default="3"), text("Color"), CONDITION, num("Bury depth", 0, 20), photo()], "HYDT"),
        ("WM", "Water meter", P, [text("Meter no."), choice("Size", ['5/8"', '3/4"', '1"', '1-1/2"', '2"', '3"', '4"', '6"'])], "METR"),
        ("CSTP", "Curb stop", P, [], "VALV"),
        ("WVLT", "Water vault / manhole", P, [RIM, STRUCT_MAT, LID, DEPTH, photo()], "STRC"),
        ("BFP", "Backflow preventer", P, [PIPE_SIZE], "VALV"),
        ("PIV", "Post indicator valve", P, [], "VALV"),
        ("FDC", "Fire department connection", P, [], "HYDT"),
        ("WELL", "Water well", P, [choice("Use", ["Domestic", "Irrigation", "Municipal", "Stock", "Abandoned"]), num("Casing diameter (in)", 0, 60, 1), text("Permit no."), photo()], "WELL"),
        ("SPKH", "Sprinkler head", P, [], "IRRG"),
        ("IRBX", "Irrigation valve box", P, [], "IRRG"),
        ("IRL", "Irrigation line", L, [PIPE_SIZE], "IRRG"),
    ]),
    ("Sanitary sewer", "V-SSWR", "#008000", [
        ("SS", "Sanitary sewer line", L, [SEWER_PIPE, PIPE_SIZE, choice("Flow", ["Gravity", "Force main"], default="Gravity"), OWNER], "MAIN"),
        ("SSL", "Sewer service lateral", L, [SEWER_PIPE, PIPE_SIZE], "SERV"),
        ("SSMH", "Sanitary manhole", P, [RIM, INV_IN, INV_OUT, PIPES_IN, num("Depth to invert", 0, 100), STRUCT_MAT, LID, CONDITION, photo()], "MH"),
        ("CO", "Cleanout", P, [PIPE_SIZE, num("Invert", -1000, 30000, 3)], "CO"),
        ("LIFT", "Lift station", P, [num("Wet well rim", -1000, 30000, 3)], "LIFT"),
        ("SEPT", "Septic tank", P, [num("Capacity (gal)", 0, 100000, 0), STRUCT_MAT], "SEPT"),
        ("DRNF", "Drain field / leach field", A, [], "SEPT"),
        ("GRT", "Grease trap / interceptor", P, [RIM], "GRT"),
    ]),
    ("Storm drainage", "V-STRM", "#00C0A0", [
        ("SD", "Storm drain line", L, [STORM_PIPE, PIPE_SIZE, PIPE_SHAPE, OWNER], "MAIN"),
        ("SDMH", "Storm manhole", P, [RIM, INV_IN, INV_OUT, PIPES_IN, SUMP, STRUCT_MAT, LID, CONDITION, photo()], "MH"),
        ("CB", "Catch basin / inlet", P, [choice("Inlet", ["Curb inlet", "Grate inlet", "Combination", "Area drain", "Slotted drain", "Drop inlet"], required=True),
                                         RIM, INV_OUT, SUMP, num("Grate width", 0, 20), num("Grate length", 0, 20), STRUCT_MAT, CONDITION, photo()], "INLT"),
        ("AD", "Area / yard drain", P, [RIM, PIPE_SIZE], "INLT"),
        ("TRD", "Trench drain", L, [WIDTH], "INLT"),
        ("OUTF", "Outfall", P, [num("Invert", -1000, 30000, 3), PIPE_SIZE, STORM_PIPE, photo()], "OUTF"),
        ("DS", "Downspout", P, [choice("Discharge", ["Splash block", "Underground", "Surface", "Rain barrel"])], "DSPT"),
        ("UD", "Underdrain", L, [PIPE_SIZE], "UNDR"),
        ("BMP", "Stormwater BMP", A, [choice("Type", ["Bioretention", "Rain garden", "Sand filter", "Permeable pavement", "Swale", "Hydrodynamic separator", "Other"])], "BMP"),
    ]),
    ("Gas utilities", "V-NGAS", "#FFFF00", [
        ("GAS", "Gas line", L, [choice("Material", ["Steel", "PE", "Cast iron", "Copper", "Unknown"]), PIPE_SIZE, choice("Pressure", ["Low", "Medium", "High", "Transmission"]), DEPTH, LOCATE, OWNER], "MAIN"),
        ("GSL", "Gas service line", L, [PIPE_SIZE], "SERV"),
        ("GV", "Gas valve", P, [PIPE_SIZE], "VALV"),
        ("GMTR", "Gas meter", P, [text("Meter no.")], "METR"),
        ("GREG", "Gas regulator station", P, [], "REGS"),
        ("GMK", "Gas line marker", P, [text("Legend / phone")], "MRKR"),
    ]),
    ("Electric utilities", "V-POWR", "#FF4040", [
        ("OHE", "Overhead electric", L, [VOLTAGE, num("Wires", 1, 12, integer=True), num("Low wire height", 0, 300), OWNER], "OVHD"),
        ("UGE", "Underground electric", L, [VOLTAGE, DEPTH, LOCATE, OWNER], "UNDR"),
        ("PP", "Power pole", P, [text("Pole no."), choice("Material", ["Wood", "Steel", "Concrete", "Fiberglass"], default="Wood"), HEIGHT,
                                 choice("Equipment", ["None", "Transformer", "Switch", "Riser", "Street light", "Multiple"], default="None"), OWNER, photo()], "POLE"),
        ("GUY", "Guy anchor", P, [], "POLE"),
        ("LP", "Light pole", P, [choice("Pole", ["Steel", "Aluminum", "Concrete", "Wood", "Fiberglass"]), HEIGHT, num("Fixtures", 1, 8, integer=True, default="1")], "LITE"),
        ("XFMR", "Pad-mounted transformer", P, [text("Unit no."), OWNER], "XFMR"),
        ("EPED", "Electric pedestal / junction box", P, [], "PED"),
        ("EHH", "Electric handhole / pull box", P, [LID], "HH"),
        ("EMH", "Electric manhole / vault", P, [RIM, LID], "MH"),
        ("EMTR", "Electric meter", P, [text("Meter no.")], "METR"),
        ("TTWR", "Transmission tower", P, [text("Structure no."), HEIGHT, OWNER], "TOWR"),
        ("SUBS", "Substation fence", A, [OWNER], "SUBS"),
        ("EVCH", "EV charger", P, [], "EVCH"),
    ]),
    ("Communications", "V-COMM", "#FF8000", [
        ("OHC", "Overhead communication", L, [choice("Type", ["Telephone", "Cable TV", "Fiber", "Mixed"]), OWNER], "OVHD"),
        ("UGC", "Underground communication", L, [choice("Type", ["Telephone", "Cable TV", "Fiber", "Duct bank"]), DEPTH, LOCATE, OWNER], "UNDR"),
        ("FO", "Fiber optic line", L, [num("Ducts", 1, 48, integer=True), DEPTH, OWNER], "FIBR"),
        ("TPED", "Telecom pedestal", P, [OWNER], "PED"),
        ("THH", "Telecom handhole", P, [LID, OWNER], "HH"),
        ("TMH", "Telecom manhole", P, [RIM, OWNER], "MH"),
        ("FOMK", "Fiber / telecom marker", P, [text("Legend / phone")], "MRKR"),
        ("CELL", "Cell tower", P, [HEIGHT, OWNER], "TOWR"),
    ]),
    ("Pipeline integrity", "V-PIPE", "#8000FF", [
        ("PCL", "Pipeline centerline", L, [PRODUCT, PIPE_SIZE, num("Wall thickness (in)", 0, 3, 3), COATING, text("Line ID"), OWNER, LOCATE], "CNTR"),
        ("DOC", "Depth of cover", P, [num("Cover", 0, 100, 2, required=True), choice("Measured", ["Probe", "Locator", "Exposed", "Tape to top of pipe"], default="Locator"), text("Line ID")], "DOC"),
        ("TSTA", "CP test station", P, [choice("Station", ["Potential", "Bond", "Insulating joint", "Coupon", "Casing", "Foreign crossing"], required=True), text("Station ID"),
                                       num("On potential (mV)", -5000, 5000, 0), num("Off potential (mV)", -5000, 5000, 0), CONDITION, photo()], "CP"),
        ("RECT", "Rectifier", P, [text("Rectifier ID"), num("Output volts", 0, 500, 1), num("Output amps", 0, 500, 1)], "CP"),
        ("ANBD", "Anode / ground bed", P, [choice("Anode", ["Magnesium", "Zinc", "Impressed current", "Ribbon"])], "CP"),
        ("PMKR", "Pipeline marker", P, [choice("Marker", ["Line marker post", "Aerial marker", "Flush marker", "Casing vent", "Warning sign"], required=True), text("Legend / phone"), CONDITION, photo()], "MRKR"),
        ("CVNT", "Casing vent", P, [], "CASE"),
        ("CASE", "Casing end", P, [PIPE_SIZE, choice("End", ["Upstream", "Downstream"])], "CASE"),
        ("XING", "Crossing", P, [choice("Crosses", ["Road", "Railroad", "Water", "Foreign pipeline", "Utility", "Other"], required=True), text("Crossed feature / owner"), num("Separation", 0, 100)], "XING"),
        ("FLX", "Foreign line crossing", P, [OWNER, PRODUCT, num("Separation", 0, 100)], "XING"),
        ("GW", "Girth weld", P, [text("Weld ID", required=True), num("Joint no.", 0, 1000000, integer=True), num("Joint length", 0, 200), choice("Exposed", ["Yes", "No"], default="Yes"), photo()], "WELD"),
        ("LSW", "Long seam weld position", P, [text("Clock position (hh:mm)", max_length=5)], "WELD"),
        ("ANOM", "Pipe anomaly", P, [choice("Anomaly", ["External corrosion", "Internal corrosion", "Dent", "Gouge", "Crack", "Coating damage", "Lamination", "Weld anomaly", "Other"], required=True),
                                    text("Clock position (hh:mm)", max_length=5), num("Axial length (in)", 0, 1000, 2), num("Depth (% WT)", 0, 100, 1), text("ILI feature ID"), photo(required=True)], "ANOM"),
        ("ILIR", "ILI reference / AGM", P, [text("AGM ID", required=True), text("Run")], "AGM"),
        ("DIG", "Dig / bell-hole limits", A, [text("Dig ID", required=True), choice("Purpose", ["ILI anomaly", "DA direct examination", "Repair", "Tie-in", "Damage prevention", "Other"]), date("Dug")], "DIG"),
        ("BEND", "Field bend / elbow", P, [num("Bend angle", 0, 180, 1), choice("Bend", ["Field bend", "Factory elbow", "Overbend", "Sag bend", "Side bend"])], "FTNG"),
        ("TEE", "Tee / branch", P, [PIPE_SIZE], "FTNG"),
        ("MLV", "Mainline valve", P, [text("Valve ID"), choice("Actuator", ["Manual", "Gas over oil", "Electric", "Hydraulic"])], "VALV"),
        ("PIG", "Pig launcher / receiver", P, [choice("Trap", ["Launcher", "Receiver"])], "VALV"),
        ("REPR", "Repair", P, [choice("Repair", ["Type A sleeve", "Type B sleeve", "Composite wrap", "Clamp", "Recoat", "Cut-out"], required=True), num("Length", 0, 100), date("Installed")], "REPR"),
        ("WTC", "Wall thickness / grade change", P, [num("Wall thickness (in)", 0, 3, 3), text("Grade")], "FTNG"),
        ("PROW", "Pipeline right-of-way edge", L, [WIDTH], "ROW"),
        ("HCA", "HCA / class location boundary", L, [text("Designation")], "HCA"),
    ]),
    ("Miscellaneous", "V-MISC", "#808080", [
        ("NOTE", "Note", P, [text("Note", required=True, max_length=250)], "NOTE"),
        ("PHO", "Photo point", P, [photo(required=True), text("Direction"), NOTES], "PHOT"),
        ("TEMP", "Temporary point", P, [], "TEMP"),
        ("STK", "Construction stake", P, [text("Station"), num("Offset", -1000, 1000), num("Cut (+) / fill (-)", -1000, 1000, 2), text("Marked on stake")], "STAK"),
        ("HUB", "Hub & tack / lath", P, [], "STAK"),
        ("BORE", "Soil boring", P, [text("Boring ID", required=True), num("Boring depth", 0, 1000)], "GEOT"),
        ("MW", "Monitoring well", P, [text("Well ID", required=True), num("Top of casing", -1000, 30000, 3)], "GEOT"),
        ("PERC", "Perc / test pit", P, [text("Test ID")], "GEOT"),
        ("LOCM", "Utility locate mark", P, [choice("Utility", ["Electric (red)", "Gas/oil (yellow)", "Communication (orange)", "Water (blue)", "Sewer/storm (green)", "Reclaimed (purple)", "Proposed (white)", "Survey (pink)"], required=True),
                                          text("Ticket no."), date("Marked")], "LOCT"),
        ("UNKU", "Unknown utility", P, [NOTES, photo()], "UNKN"),
        ("UNK", "Unidentified object", P, [NOTES, photo()], "UNKN"),
        ("OBST", "Obstruction", P, [NOTES], "OBST"),
        ("LIMS", "Limits of survey", L, [], "LIMS"),
    ]),
]

RESERVED = set(CONTROL.values())


def build():
    codes = []
    seen = set()
    for group, prefix, color, rows in GROUPS:
        for code, desc, typ, attrs, minor in rows:
            assert code.isalpha() and code.isupper(), code
            assert code not in RESERVED, f"{code} is a control word"
            assert code not in seen, f"{code} defined twice"
            names = [a["name"].lower() for a in attrs]
            assert len(names) == len(set(names)), f"{code}: repeated attribute"
            seen.add(code)
            codes.append({
                "code": code,
                "description": desc,
                "group": group,
                "type": typ,
                "layer": f"{prefix}-{minor}",
                "color": color,
                "attributes": attrs,
            })
    return {"format": "opensurvey-feature-library", "version": 1, "name": "OpenSurvey Standard",
            "control": CONTROL, "codes": codes}


def main():
    root = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
    out = os.path.join(root, "app", "src", "main", "assets", "libraries", "OpenSurvey_Standard.json")
    lib = build()
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        json.dump(lib, f, indent=2, ensure_ascii=False)
        f.write("\n")
    by_type = {}
    for c in lib["codes"]:
        by_type[c["type"]] = by_type.get(c["type"], 0) + 1
    print(f"{out}: {len(lib['codes'])} codes {by_type}, {len(GROUPS)} groups", file=sys.stderr)


if __name__ == "__main__":
    main()
