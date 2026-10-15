#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 Brandon Cary
# SPDX-License-Identifier: Apache-2.0
"""
Writes the OpenSurvey Standard library as an FXL feature library, so it can be opened and edited
in FXL feature-library editors and loaded by field software that reads FXL.

    python3 tools/feature-library/export_fxl.py [standard|pipeline] [out.fxl]

Mapping
- Point, line and polygon codes become Point/Line/PolygonFeatureDefinition, with name (our
  description), category (our group), layer and colour; code groups become
  FeatureCodeGroupDefinitions.
- Attributes: text -> StringAttribute, whole numbers -> IntegerAttribute, numbers ->
  DoubleAttribute, pick lists -> ListAttribute, photos -> PhotoAttribute, dates -> DateAttribute.
  "Required" becomes EntryMethod="Required".
- Control codes: ST Start, END End, CLO Close, POC StartArc, PT EndArc. FXL has no types for
  POL, MP and PI; those words are OpenSurvey-only (see docs/linework-codes.md).
"""
import datetime
import os
import sys
from xml.sax.saxutils import escape, quoteattr

sys.path.insert(0, os.path.dirname(__file__))
from build_standard_library import build  # noqa: E402

FXL_CONTROL = [("Start", "StartLine", "start"), ("End", "EndLine", "end"), ("Close", "CloseLine", "close"),
               ("StartArc", "StartTangentArc", "arcStart"), ("EndArc", "EndTangentArc", "arcEnd")]

# Ground-describing groups go into surfaces; utilities, notes and boundary lines don't.
SURFACE_GROUPS = {"Roads & transportation", "Water features & drainage", "Topography & terrain", "Topography & reference"}
SURFACE_CODES = {"NG", "FGR", "GND", "SPOT"}

DOUBLE_MAX = "1.7976931348623157E+308"
INT_MIN, INT_MAX = "-2147483648", "2147483647"


def argb(hex_rgb):
    return "FF" + hex_rgb.lstrip("#").upper()


def a(**kv):
    return " ".join(f"{k}={quoteattr(str(v))}" for k, v in kv.items())


def fmt(v):
    if v is None:
        return None
    return str(int(v)) if float(v) == int(v) else repr(float(v))


def attribute_xml(at, ind):
    entry = "Required" if at.get("required") else "Optional"
    name, kind = at["name"], at["kind"]
    default = at.get("default")
    if kind == "text":
        extra = {"DefaultValue": default} if default is not None else {}
        return f'{ind}<StringAttribute {a(Name=name, Description=name, EntryMethod=entry, **extra, MaximumLength=at.get("maxLength", 100))} />'
    if kind == "date":
        return f'{ind}<DateAttribute {a(Name=name, Description=name, EntryMethod=entry)} />'
    if kind == "photo":
        return f'{ind}<PhotoAttribute {a(Name=name, Description=name, EntryMethod=entry)} />'
    if kind == "number":
        extra = {"DefaultValue": default} if default is not None else {}
        if at.get("integer"):
            lo = fmt(at.get("min")) or INT_MIN
            hi = fmt(at.get("max")) or INT_MAX
            return f'{ind}<IntegerAttribute {a(Name=name, Description=name, EntryMethod=entry, **extra, MinimumValue=lo, MaximumValue=hi)} />'
        lo = fmt(at.get("min")) or "-" + DOUBLE_MAX
        hi = fmt(at.get("max")) or DOUBLE_MAX
        return (f'{ind}<DoubleAttribute {a(Name=name, Description=name, EntryMethod=entry, **extra, MinimumValue=lo, MaximumValue=hi, NumberOfDecimals=at.get("decimals", 2))} />')
    if kind == "choice":
        items = at["options"]
        extra = {"DefaultItemIndex": items.index(default)} if default in items else {}
        out = [f'{ind}<ListAttribute {a(Name=name, Description=name, EntryMethod=entry, **extra)}>', f"{ind}  <ListItems>"]
        out += [f"{ind}    <Item>{escape(i)}</Item>" for i in items]
        out += [f"{ind}  </ListItems>", f"{ind}</ListAttribute>"]
        return "\n".join(out)
    raise ValueError(kind)


def feature_xml(c, ind="    "):
    color = argb(c["color"])
    common = dict(Code=c["code"], Name=c["description"], Category=c["group"])
    surface = "true" if c["group"] in SURFACE_GROUPS or c["code"] in SURFACE_CODES else "false"
    if c["type"] == "POINT":
        head = f'PointFeatureDefinition {a(**common, IncludeInSurface=surface, Color=color, Layer=c["layer"], PointLabelStyle="")}'
        tag = "PointFeatureDefinition"
    elif c["type"] == "LINE":
        head = ("LineFeatureDefinition " + a(**common, IncludeInSurface=surface, Color=color, Layer=c["layer"], FieldLineStyle="Solid",
                                             LineStyleName="Solid", LineStyleScale="1", LineLabelStyle="", PointLabelStyle="", PointLayer="0"))
        tag = "LineFeatureDefinition"
    else:
        head = ("PolygonFeatureDefinition " + a(**common, Layer=c["layer"], IncludeInSurface=surface, FillColor=color, FillTransparency="50",
                                                FieldBorderLineStyle="Solid", BorderColor=color, BorderLineStyleName="Solid", BorderLineStyleScale="1",
                                                PolygonLabelStyle="", PointLabelStyle="", PointLayer="0"))
        tag = "PolygonFeatureDefinition"
    if not c["attributes"]:
        return f"{ind}<{head} />"
    lines = [f"{ind}<{head}>", f"{ind}  <Attributes>"]
    lines += [attribute_xml(at, ind + "    ") for at in c["attributes"]]
    lines += [f"{ind}  </Attributes>", f"{ind}</{tag}>"]
    return "\n".join(lines)


def to_fxl(lib, now=None):
    now = now or datetime.datetime.now().replace(microsecond=0).isoformat()
    codes = lib["codes"]
    out = ['<?xml version="1.0" encoding="utf-8" standalone="yes"?>',
           f"<!--{lib['name']} feature library. Generated by tools/feature-library/export_fxl.py. Apache-2.0.-->",
           f'<FeatureCodingDefinitions {a(CreationDate=now, DateModified=now, SchemaVersion="9", Author="OpenSurvey Collector")} xmlns="http://trimble.com/schema/fxl">']
    # One solid line style, our own.
    out += ['  <LineStyleDefinitions Version="3.0" xmlns="http://trimble.com/schema/linestyle">',
            '    <LineStyleDefinition Name="Solid" Description="Continuous line">',
            '      <Units Reference="Paper" Length="Metric" />',
            "      <PatternType>PartToJoin</PatternType>",
            '      <Pattern TotalLength="1.000000" EndLength="1.000000">',
            '        <Line Color="Empty" LineWeight="1">',
            '          <Location X="0.000000" Y="0.000000" />',
            '          <Location X="1.000000" Y="0.000000" />',
            "        </Line>",
            "      </Pattern>",
            "    </LineStyleDefinition>",
            "  </LineStyleDefinitions>"]
    # Layers: "0" plus every layer the codes use, coloured like the first code on it.
    layers = {"0": "#FFFFFF"}
    for c in codes:
        layers.setdefault(c["layer"], c["color"])
    out.append("  <LayerDefinitions>")
    for name, color in layers.items():
        out += ["    <LayerDefinition>", f"      <Name>{escape(name)}</Name>", f"      <Color>{argb(color)}</Color>",
                "      <LineStyleName>Solid</LineStyleName>", "      <LineWeight>0</LineWeight>",
                f"      <ProtectLayer>{'true' if name == '0' else 'false'}</ProtectLayer>",
                "      <LayerGroup>&lt;&lt;None&gt;&gt;</LayerGroup>", "      <DisplayPriority>64</DisplayPriority>",
                "      <Print>true</Print>", "    </LayerDefinition>"]
    out.append("  </LayerDefinitions>")
    out.append("  <ControlCodeDefinitions>")
    for typ, desc, key in FXL_CONTROL:
        out.append(f'    <ControlCodeDefinition {a(Type=typ, Description=desc, Code=lib["control"][key])} />')
    out.append("  </ControlCodeDefinitions>")
    out.append("  <FeatureDefinitions>")
    out += [feature_xml(c) for c in codes]
    out.append("  </FeatureDefinitions>")
    out.append("  <FeatureCodeGroupDefinitions>")
    groups = {}
    for c in codes:
        groups.setdefault(c["group"], []).append(c["code"])
    for g, members in groups.items():
        out.append(f"    <FeatureCodeGroupDefinition {a(Name=g)}>")
        out.append("      <Items>")
        out += [f"        <Item>\n          <Code>{escape(m)}</Code>\n        </Item>" for m in members]
        out.append("      </Items>")
        out.append("    </FeatureCodeGroupDefinition>")
    out.append("  </FeatureCodeGroupDefinitions>")
    out.append("</FeatureCodingDefinitions>")
    return "\n".join(out) + "\n"


def main():
    root = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
    which = sys.argv[1] if len(sys.argv) > 1 else "standard"
    if which == "pipeline":
        from build_pipeline_library import build as build_pipeline
        lib, default = build_pipeline(), "OpenSurvey_Pipeline.fxl"
    else:
        lib, default = build(), "OpenSurvey_Standard.fxl"
    path = sys.argv[2] if len(sys.argv) > 2 else os.path.join(root, "tools", "feature-library", default)
    with open(path, "w", encoding="utf-8", newline="\r\n") as f:
        f.write(to_fxl(lib))
    print(path, file=sys.stderr)


if __name__ == "__main__":
    main()
