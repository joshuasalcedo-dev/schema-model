#!/usr/bin/env python3
"""Generates the schema.org vocabulary as Java types (src/main/java/io/joshuasalcedo/schema/schemaorg).

    python generate.py                       # downloads the latest vocabulary
    python generate.py path/to/schemaorg-current-https.jsonld

Every schema.org type becomes an interface with a getter and a setter per property, extending the interfaces of its
schema.org parents (multiple inheritance works: LocalBusiness extends Organization, Place), and a plain class
implementing it (LocalBusinessImpl) that holds every field it has, its own and inherited. No behaviour: data only.

- Packages follow schema.org's branches: action, creativework, event, organization, person, place, product,
  medical, bio, intangible (split into enumeration, structuredvalue, service and the rest). Thing is in the root
  package. Implementations are in each package's impl subpackage. A type with several parents goes where its first
  parent's branch is.
- A property is declared once, on the highest types that have it; its Java type:
  - a reference to other types is typed as their nearest common type (author: Person or Organization -> Thing);
    a type wins over text, so image (ImageObject or URL) is an ImageObject
  - an enumeration is a Java enum of its members (an enumeration with sub-enumerations is an interface they
    implement); a type wins over an enumeration, and an enumeration over text
  - data types: Text String, URL java.net.URI, Number java.math.BigDecimal, Integer Long, Float Double, Boolean
    Boolean, Date java.time.LocalDate, DateTime java.time.OffsetDateTime, Time java.time.LocalTime, Duration
    java.time.Duration; quantities (Distance, Mass, Energy) are text such as "5 km"; mixed data types are String
  - one value per property, although schema.org allows several
- Every interface, getter and enumeration carries its schema.org name and description in an annotation (the
  template package), which SchemaOrgTemplate reads to build schema-model models from the fields you choose.
- Left out: superseded terms, the meta layer (schema.org describing itself) and terms of other vocabularies.

Only the standard library is used.
"""
import collections
import datetime
import json
import pathlib
import re
import sys
import urllib.request

SOURCE = "https://schema.org/version/latest/schemaorg-current-https.jsonld"
HERE = pathlib.Path(__file__).resolve().parent
BASE = "io.joshuasalcedo.schema.schemaorg"
SRC = HERE / "src" / "main" / "java"
ROOT = SRC / pathlib.Path(*BASE.split("."))

DATATYPES = {
    "schema:Text": "String", "schema:URL": "java.net.URI", "schema:CssSelectorType": "String",
    "schema:XPathType": "String", "schema:PronounceableText": "String", "schema:Number": "java.math.BigDecimal",
    "schema:Float": "Double", "schema:Integer": "Long", "schema:Boolean": "Boolean",
    "schema:Date": "java.time.LocalDate", "schema:DateTime": "java.time.OffsetDateTime",
    "schema:Time": "java.time.LocalTime", "schema:Duration": "java.time.Duration", "schema:Quantity": "String",
    "schema:DataType": "String",
}
BRANCHES = {  # schema.org branch -> package (relative to BASE)
    "schema:Action": "action", "schema:CreativeWork": "creativework", "schema:Event": "event",
    "schema:Organization": "organization", "schema:Person": "person", "schema:Place": "place",
    "schema:Product": "product", "schema:MedicalEntity": "medical", "schema:BioChemEntity": "bio",
    "schema:Taxon": "bio", "schema:Enumeration": "intangible.enumeration",
    "schema:StructuredValue": "intangible.structuredvalue", "schema:Service": "intangible.service",
    "schema:Intangible": "intangible",
}
KEYWORDS = set("""abstract assert boolean break byte case catch char class const continue default do double else enum
extends final finally float for goto if implements import instanceof int interface long native new package private
protected public return short static strictfp super switch synchronized this throw throws transient try void volatile
while record var yield sealed permits true false null""".split())
JAVA_LANG = {"String", "Object", "Boolean", "Long", "Double", "Override", "Class"}  # what the generated code uses
ANNOTATIONS = BASE + ".template"
DIGITS = ["Zero", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine"]


# ---------- reading ----------

def load(argv):
    if len(argv) > 1:
        return json.load(open(argv[1], encoding="utf-8"))
    with urllib.request.urlopen(SOURCE) as r:
        return json.load(r)


def as_list(v):
    return [] if v is None else v if isinstance(v, list) else [v]


def refs(v):
    return [x["@id"] for x in as_list(v) if isinstance(x, dict) and "@id" in x]


def text(v):
    for x in as_list(v):
        if isinstance(x, str):
            return x
        if isinstance(x, dict) and "@value" in x:
            return x["@value"]
    return ""


def types(n):
    return as_list(n.get("@type"))


def excluded(n):
    return ("schema:supersededBy" in n or not n["@id"].startswith("schema:")
            or "https://meta.schema.org" in refs(n.get("schema:isPartOf")))


def java_name(label):
    """A type or constant name: the label, with a leading digit spelled out (3DModel -> ThreeDModel)."""
    name = re.sub(r"[^A-Za-z0-9_]", "_", label)
    return DIGITS[int(name[0])] + name[1:] if name[0].isdigit() else name


def member_name(label):
    name = java_name(label)
    return name + "_" if name in KEYWORDS else name


# ---------- the vocabulary ----------

class Vocabulary:
    def __init__(self, graph):
        self.nodes = {n["@id"]: n for n in graph}
        self.classes = {i: n for i, n in self.nodes.items() if "rdfs:Class" in types(n) and not excluded(n)}
        self.props = {i: n for i, n in self.nodes.items() if "rdf:Property" in types(n) and not excluded(n)}
        self.parents = {c: [p for p in refs(n.get("rdfs:subClassOf")) if p in self.classes]
                        for c, n in self.classes.items()}
        self._anc = {}
        self.datatype = {c: self._datatype(c) for c in self.classes}
        self.enums = {c for c in self.classes if "schema:Enumeration" in self.ancestors(c) and not self.datatype[c]}
        self.types = sorted(c for c in self.classes if self.datatype[c] is None and c not in self.enums)
        self.type_set = set(self.types)
        self.members = collections.defaultdict(list)
        for i, n in self.nodes.items():
            if excluded(n) or "rdfs:Class" in types(n) or "rdf:Property" in types(n):
                continue
            for t in types(n):
                if t in self.enums:
                    self.members[t].append(text(n.get("rdfs:label")) or i[7:])
        self.enum_children = collections.defaultdict(list)
        for e in self.enums:
            for p in self.parents[e]:
                if p in self.enums:
                    self.enum_children[p].append(e)

    def ancestors(self, c):
        """The class and every class above it, nearest first."""
        if c not in self._anc:
            out, todo = [], [c]
            while todo:
                x = todo.pop(0)
                if x not in out:
                    out.append(x)
                    todo += self.parents.get(x, [])
            self._anc[c] = out
        return self._anc[c]

    def _datatype(self, c):
        for a in self.ancestors(c):
            if a in DATATYPES:
                return DATATYPES[a]
            if "schema:DataType" in types(self.classes.get(a, {})):
                return "String"
        return None

    def type_parents(self, c):
        return [p for p in self.parents[c] if p in self.type_set]

    def label(self, i):
        return text(self.nodes[i].get("rdfs:label")) or i[7:]

    def comment(self, i):
        return text(self.nodes[i].get("rdfs:comment"))

    def package(self, c):
        """The package of a type or enumeration: the branch its first-parent line passes through."""
        if c == "schema:Thing":
            return BASE
        if c in self.enums:
            return BASE + ".intangible.enumeration"
        line, x = [c], c
        while self.parents.get(x):
            x = self.parents[x][0]
            line.append(x)
        for x in line:  # most specific branch first (StructuredValue before Intangible)
            if x in BRANCHES:
                return BASE + "." + BRANCHES[x]
        return BASE

    def is_enum_interface(self, e):
        """An enumeration other enumerations extend is an interface (a Java enum cannot be extended)."""
        return bool(self.enum_children.get(e)) or not self.members.get(e)


def nearest_common(v, classes):
    """The most specific class every one of them is, or None."""
    common = None
    for c in classes:
        a = v.ancestors(c)
        common = list(a) if common is None else [x for x in common if x in a]
    if not common:
        return None
    best = [x for x in common if not any(y != x and x in v.ancestors(y) for y in common)]
    return sorted(best)[0]


def property_type(v, p):
    """The class (schema: id) or Java type name a property holds."""
    ranges = refs(v.props[p].get("schema:rangeIncludes"))
    classes = [r for r in ranges if r in v.type_set]
    enums = [r for r in ranges if r in v.enums]
    dts = sorted({v.datatype[r] for r in ranges if r in v.classes and v.datatype[r]})
    if classes:
        return nearest_common(v, classes) or "schema:Thing"
    if enums:
        return nearest_common(v, enums) or "String"
    if len(dts) == 1:
        return dts[0]
    if dts and set(dts) <= {"Long", "Double", "java.math.BigDecimal"}:
        return "java.math.BigDecimal"
    return "String"


def assign(v):
    """Own properties of each type: those in its domain that no ancestor has."""
    domain = collections.defaultdict(set)
    for p, n in v.props.items():
        for c in refs(n.get("schema:domainIncludes")):
            if c in v.type_set:
                domain[c].add(p)
    own, resolved = {}, {}

    def resolve(c):
        if c in resolved:
            return resolved[c]
        resolved[c] = []
        inherited = []
        for parent in v.type_parents(c):
            for p in resolve(parent):
                if p not in inherited:
                    inherited.append(p)
        own[c] = sorted((p for p in domain[c] if p not in inherited), key=lambda p: v.label(p).lower())
        resolved[c] = inherited + own[c]
        return resolved[c]

    for c in v.types:
        resolve(c)
    return own, resolved


# ---------- writing Java ----------

def java_string(s):
    s = s.replace(chr(92) + "n", " ")
    s = re.sub(r"\[\[([^\]]+)\]\]", r"\1", s)
    s = re.sub(r"\s+", " ", s).strip()
    return '"' + s.replace("\\", "\\\\").replace('"', '\\"') + '"'


def javadoc(s, indent=""):
    s = s.replace(chr(92) + "n", " ")
    s = re.sub(r"\[\[([^\]]+)\]\]", r"\1", s)
    s = re.sub(r"\[([^\]]+)\]\(([^)]+)\)", r"\1 (\2)", s)
    s = re.sub(r"&(?!#?\w+;)", "&amp;", s)  # a bare & is invalid HTML; existing entities stay
    s = s.replace("\\", "&#92;").replace("*/", "*&#47;").replace("@", "&#64;")
    s = s.replace("<", "&lt;").replace(">", "&gt;")
    words, lines, line = s.split(), [], ""
    for w in words:
        if len(line) + len(w) + 1 > 110 - len(indent):
            lines.append(line)
            line = w
        else:
            line = (line + " " + w).strip()
    if line:
        lines.append(line)
    return "\n".join(f"{indent} * {x}" for x in lines)


class Writer:
    def __init__(self, v, own, resolved, date):
        self.v, self.own, self.resolved, self.date = v, own, resolved, date
        self.names = {c: java_name(v.label(c)) for c in list(v.types) + sorted(v.enums)}
        self.ptype = {p: property_type(v, p) for p in v.props}

    def qualified(self, c):
        return self.v.package(c) + "." + self.names[c]

    def java_type(self, p):
        t = self.ptype[p]
        return self.qualified(t) if t.startswith("schema:") else t

    def header(self, package, imports):
        lines = [f"// Generated by schema-model-schemaorg/generate.py from {SOURCE} on {self.date}.",
                 "// Do not edit: change generate.py and run it again.", f"package {package};", ""]
        own = {i for i in imports if i.rsplit(".", 1)[0] != package and not i.startswith("java.lang.")}
        lines += [f"import {i};" for i in sorted(own)]
        return "\n".join(lines) + ("\n\n" if own else "\n")

    @staticmethod
    def short(q):
        return q.rsplit(".", 1)[-1] if "." in q else q

    def write(self, package, name, body):
        path = SRC / pathlib.Path(*package.split(".")) / f"{name}.java"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(body, encoding="utf-8")

    def accessors(self, p, abstract):
        v = self.v
        label = v.label(p)
        t = self.short(self.java_type(p))
        cap = java_name(label[0].upper() + label[1:])
        field = member_name(label)
        if abstract:
            return (f"    /**\n{javadoc(v.comment(p) or label, '    ')}\n     *\n     * @return the {label}, or null\n     */\n"
                    f"    @SchemaOrgProperty(name = \"{label}\", description = {java_string(v.comment(p))})\n"
                    f"    {t} get{cap}();\n\n"
                    f"    /**\n     * Sets the {label}.\n     *\n     * @param {field} the value, or null\n     */\n"
                    f"    void set{cap}({t} {field});\n")
        return (f"    @Override\n    public {t} get{cap}() {{\n        return {field};\n    }}\n\n"
                f"    @Override\n    public void set{cap}({t} {field}) {{\n        this.{field} = {field};\n    }}\n")

    def interface(self, c):
        v = self.v
        name, package = self.names[c], v.package(c)
        parents = v.type_parents(c)
        imports = {self.qualified(p) for p in parents} | {self.java_type(p) for p in self.own[c] if "." in self.java_type(p)}
        imports |= {ANNOTATIONS + ".SchemaOrgType"} | ({ANNOTATIONS + ".SchemaOrgProperty"} if self.own[c] else set())
        extends = (" extends " + ", ".join(self.names[p] for p in parents)) if parents else ""
        body = [self.header(package, imports),
                f"/**\n{javadoc(v.comment(c))}\n *\n * @see <a href=\"https://schema.org/{v.label(c)}\">schema.org/{v.label(c)}</a>\n */",
                f"@SchemaOrgType(name = \"{v.label(c)}\", description = {java_string(v.comment(c))})",
                f"public interface {name}{extends} {{\n"]
        body += [self.accessors(p, True) for p in self.own[c]]
        self.write(package, name, "\n".join(body).rstrip() + "\n}\n")

    def implementation(self, c):
        v, name = self.v, self.names[c]
        package = v.package(c) + ".impl"
        props = self.resolved[c]
        imports = {self.qualified(c)} | {self.java_type(p) for p in props if "." in self.java_type(p)}
        clash = {self.short(i) for i in imports if self.short(i) == name + "Impl"}
        assert not clash
        body = [self.header(package, imports),
                f"/** A plain {name}: every field it has, with no behaviour. */",
                f"public class {name}Impl implements {name} {{\n"]
        body += [f"    private {self.short(self.java_type(p))} {member_name(v.label(p))};" for p in props]
        body += ["", f"    /** An empty {name}. */", f"    public {name}Impl() {{\n    }}\n"]
        body += [self.accessors(p, False) for p in props]
        self.write(package, name + "Impl", "\n".join(body).rstrip() + "\n}\n")

    def enumeration(self, e):
        v = self.v
        name, package = self.names[e], v.package(e)
        parents = [p for p in v.parents[e] if p in v.enums]
        members = sorted(set(v.members.get(e, [])))
        every = sorted({m for x in v.enums if e in v.ancestors(x) for m in v.members.get(x, [])})
        doc = (f"/**\n{javadoc(v.comment(e))}\n *\n * @see <a href=\"https://schema.org/{v.label(e)}\">schema.org/{v.label(e)}</a>\n */\n"
               f"@SchemaOrgEnumeration(name = \"{v.label(e)}\", description = {java_string(v.comment(e))},\n"
               f"        values = {{{', '.join(java_string(m) for m in every)}}})")
        enum_imports = {ANNOTATIONS + ".SchemaOrgEnumeration"}
        if v.is_enum_interface(e):
            extends = (" extends " + ", ".join(self.names[p] for p in parents)) if parents else ""
            body = f"{self.header(package, enum_imports)}{doc}\npublic interface {name}{extends} {{\n"
            if members:  # its own members, beside its sub-enumerations
                implements = name
                body += (f"\n    /** The members of {name} itself. */\n    enum Member implements {implements} {{\n"
                         + ",\n".join(f"        /** schema.org/{m}. */\n        {member_name(m)}" for m in members)
                         + "\n    }\n")
            self.write(package, name, body + "}\n")
            return
        implements = (" implements " + ", ".join(self.names[p] for p in parents)) if parents else ""
        constants = ",\n".join(f"    /** schema.org/{m}. */\n    {member_name(m)}" for m in members)
        self.write(package, name, f"{self.header(package, enum_imports)}{doc}\npublic enum {name}{implements} {{\n{constants}\n}}\n")


def main():
    v = Vocabulary(load(sys.argv)["@graph"])
    own, resolved = assign(v)
    w = Writer(v, own, resolved, datetime.date.today().isoformat())

    problems = []
    seen = {}
    for c, n in w.names.items():
        if n in seen:
            problems.append(f"{c} and {seen[n]} would both be {n}")
        seen[n] = c
        if n in JAVA_LANG:
            problems.append(f"{c} would hide java.lang.{n}")
    for c in v.types:
        caps = [java_name(v.label(p)[0].upper() + v.label(p)[1:]) for p in resolved[c]]
        dup = {x for x in caps if caps.count(x) > 1}
        if dup:
            problems.append(f"{c} has properties that clash: {dup}")
    if problems:
        sys.exit("\n".join(problems))

    for old in list(ROOT.rglob("*.java")) if ROOT.exists() else []:  # only what this script wrote
        if old.read_text(encoding="utf-8").startswith("// Generated by schema-model-schemaorg/generate.py"):
            old.unlink()
    for c in v.types:
        w.interface(c)
        w.implementation(c)
    for e in sorted(v.enums):
        w.enumeration(e)

    entries = ",\n".join(f'            Map.entry("{v.label(c)}", {w.qualified(c)}.class)' for c in v.types)
    w.write(ANNOTATIONS, "SchemaOrgTypes",
            f"// Generated by schema-model-schemaorg/generate.py from {SOURCE} on {w.date}.\n"
            f"// Do not edit: change generate.py and run it again.\npackage {ANNOTATIONS};\n\nimport java.util.Map;\n\n"
            f"/** Every schema.org type by its name: {len(v.types)} of them, read from schema.org on {w.date}. */\n"
            f"public final class SchemaOrgTypes {{\n\n    /** schema.org's name -> the generated interface. */\n"
            f"    public static final Map<String, Class<?>> ALL = Map.ofEntries(\n{entries});\n\n"
            f"    /** Where they were read from. */\n    public static final String SOURCE = \"{SOURCE}\";\n\n"
            f"    /** When. */\n    public static final String GENERATED = \"{w.date}\";\n\n"
            f"    private SchemaOrgTypes() {{\n    }}\n}}\n")

    for package in sorted({v.package(c) for c in list(v.types) + list(v.enums)}):
        members = [c for c in list(v.types) + list(v.enums) if v.package(c) == package]
        w.write(package, "package-info",
                f"// Generated by schema-model-schemaorg/generate.py on {w.date}.\n"
                f"/**\n * schema.org types: {', '.join(sorted(w.names[c] for c in members))[:900]}.\n */\npackage {package};\n")
        if any(c in v.type_set for c in members):
            w.write(package + ".impl", "package-info",
                    f"// Generated by schema-model-schemaorg/generate.py on {w.date}.\n"
                    f"/** Plain implementations of the schema.org types in {{@link {package}}}. */\npackage {package}.impl;\n")

    by_package = collections.Counter(v.package(c) for c in v.types)
    print(f"{len(v.types)} types (interface + class), {len(v.enums)} enumerations, "
          f"{len({p for c in v.types for p in own[c]})} properties")
    for p, n in sorted(by_package.items()):
        print(f"  {p}: {n}")


if __name__ == "__main__":
    main()
