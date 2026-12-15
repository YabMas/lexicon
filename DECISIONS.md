# Lexicon: decisions

Newest last. Each entry says what was decided and, where the choice was
real, what was rejected and why. An entry that turns out wrong is
superseded by a later one that cites it, never edited away.

As of the entry "2026-11-17: Lexicon declares and never evaluates",
entries about changes, codecs, conditions and guards describe the layer
the application keeps, not this library.

## 2026-10-28: share the vocabulary, not the shape

The domain owns the attributes and the entity graph. Table layout, queries
and writes are the store's, joined by one declared, checked binding.
- Qualified keys for every domain value.
- An entity's attributes are named for the entity, whatever table holds
  them.

**Rejected:** a vocabulary derived from the database. It would leak table
names and storage splits into the domain.

**Rejected:** storage facts on the entity (`:lexicon/table`). That is the
annotated-model lineage of Prisma and Fulcro RAD.

## 2026-10-28: no notation of Lexicon's own

Entities are Malli maps, views are EQL, and criteria are honeysql.

**Rejected:** helper functions and inverted mapping maps, a home-grown DSL
for what those notations already spell.

## 2026-10-28: reads generated, writes never

A view plus criteria compiles to one inspectable query. A command takes a
change, decides, and asks the store for a named row change.

**Rejected:** updatable views and lenses.

**Rejected:** authorization in the model.

**Rejected:** an ambient registry.

## 2026-10-28: an entity's id is `<name>/id`

An entity is a map whose keys share its name as namespace; its id key is
`<name>/id`, and a reference to it is `:lexicon/ref`.

**Rejected:** a separate marker for ids, a second notation for what the key
and `:lexicon/ref` already say.

## 2026-10-28: an entity may extend a base table

An entity may be stored as its own row plus the base row it extends
(`:extends`).

**Rejected:** a base entity the subtypes refer to, when the domain never
speaks of the base apart from its subtypes.

## 2026-11-02: changes are specified, not interpreted

A change stays a Malli schema that `row` checks and encodes. The caller's
named write applies it.

**Rejected:** commands returning changes as data for a generic interpreter to
apply. For mostly CRUD commands it adds more complexity than it removes.

**Open:** making the coercion impossible to skip; see OPEN-QUESTIONS.md.

## 2026-11-02: storage leaves the library

Two things now live outside Lexicon:
- **The SQL compiler.** A view is data (`root-of`, `items-of`) that a store
  reads in its own terms. A store whose queries are EQL reads it by
  renaming keys.
- **The storage rules of Lexicon's transformer:** json text to `Instant`
  or UUID, `java.sql.Date`. Undoing how a store represents a value is the
  store's. The transformer now converts only what plain data cannot
  carry, text ↔ keyword.

**Why:** a timestamp arriving as text is a fact about json aggregation, and
the domain library had no business knowing it. A compiler that knows both
an attribute and a column is the coupling of two models, and belongs to
neither.

**Rejected:** a mapping library between Lexicon and a relational store. If
composing the two needs a library of its own, one of them is missing a
piece; here, the store's own query language. With it, the application's
rename is the whole composition.

**Rejected:** derived attributes computed by an expression the binding
holds. A derived value is the store's to compute, a generated column in a
relational one, so a binding stays a rename.

**Consequence:** a `receiver` of a hand-written row relies on the row's
values already being JVM values, as JDBC returns them for a column selected
flat.

## 2026-11-11: a rule is a condition, read two ways

Who may read or change an entity is a condition over the vocabulary's
attributes (`lexicon.conditions`): existential across references and
relations (`:some`), naming the reader by parameter. Two readings come
from the one rule:

- **A read that names what it reads** (one id, a parent and what it
  contains) refuses with a position, never dropping what it may not show:
  absent and refused would otherwise read the same.
- **A list** ("every org this reader may see") applies the rule as its
  filter. A list asks which roots the reader may see, so leaving a root
  out answers it, and counts and pages are of what it admits.

An entity stated as contained is its container's (see "containment
guards nothing unstated"). A guard decides where a view enters what it guards, and a
step along the containment stays with the instance decided.

**Why:** a check and a read that run apart can disagree, and a rule
written as a predicate over read facts serves only the read that selected
them: a list needs a second copy, and the copies drift.

**Rejected:** a list form kept beside each predicate, held to it by a
parity check. Two copies per rule, and a sampled check catches only the
drift its sample reaches.

**Rejected:** reading candidates and filtering them in memory. Pages and
counts come out wrong, and every candidate is read.

**Rejected:** grants stored as tuples (relationship-based access): a
second source of truth to keep in step with the data, and rules over
attributes (same org, a setting) are not relationships.

**Bounds:** conditions test values and existence only. No joins in
results, no aggregates, no graph queries.

## 2026-11-11: the store evaluates a decision; `holds?` is its meaning

A read for a reader is a plan (`guards/plan`): the view with a decision,
`'(k {:holds c})`, wherever a guard decides, one per action. A store
evaluates each in the query that reads the value, and `refusals` reads
the booleans back as positions. `holds?` evaluates a condition over a
value in memory; it is the meaning a store is tested against, not a
second evaluator in production.

**Why:** two evaluators of one rule, the store's for lists and an
in-memory one for reads, agree only as far as a test makes them. They did
not on nil, until a generative test found it. Selecting everything the
in-memory one decides on also made the read select relations twice under
generated names. A decision is a derived attribute (whether `c` holds of
this entity), which the store computes as it computes any other.

**Rejected:** selecting the facts and deciding in memory: the two
evaluators above, and a value that carries rows it never shows.

**Rejected:** a decision as a filter on the query. A refused entity would
read as one that is not there.

## 2026-11-11: conditions are Lexicon's own language

Conditions keep honeysql's operators (`:=`, `:in`, `:and`, `:or`,
`:not`) and add `:some`, but their meaning is Lexicon's: two-valued, a
literal nil a value. This supersedes "no notation of its own" for
conditions.

**Why:** a rule decided by a list and by a read has to mean one thing.
Honeysql means whatever SQL makes of it, three-valued: the `:not` of a
comparison with a NULL is unknown, so a row one reading admits the other
would leave out.

**Rejected:** emitting SQL from Lexicon with the two-valued meaning built
in. SQL's logic is the store's to undo, as any representation is.

## 2026-11-12: a `:where` is a condition

What a read selects by, and what a view filters a relation by, is a
condition: normalized against the entity it is over, and meaning what
`holds?` says. A view carries its `:where` as written; whoever compiles
the view (a store) normalizes it, as it normalizes a read's. The
language gains the orderings (`:<`, `:<=`, `:>`, `:>=`), which hold only
between two values: nothing is before or after nil.

**Why:** a rule and a filter are joined into one query (the rows a
reader may see, of those a caller asked for). Two languages in one
`WHERE` means two meanings for `:not` and for nil in it, and a filter
that reads as a rule's but is not held to it.

**Rejected:** `lexicon/view` normalizing a view's `:where` itself.
Conditions are written in the vocabulary and views, so views cannot be
written in conditions without the vocabulary moving to a namespace
below both. A view's `:where` is checked where the view is compiled,
which is before anything is read.

**Rejected:** keeping what honeysql spells and conditions do not
(`:like`, function calls, a literal kept whole). Each needs a meaning
over a value in memory to be part of the language; none has a use yet.

**Consequence:** a literal that is no value of its attribute is
refused, where a store would have compared it or failed on it. A nil
literal is never refused: it is the absence of a value, compared as one.

## 2026-11-11: three namespaces, one library

`lexicon` (vocabulary, views, changes, codecs), `lexicon.conditions`
(written in the vocabulary) and `lexicon.guards` (written in both, and in
views). A library may be several namespaces, as Malli is.

**Why:** the conditions and the guard placement hide different decisions,
the normal form and meaning on one side, where a rule decides on the
other, and most users of conditions decide no access. In one namespace
they were seven concepts in a thousand lines.

**Rejected:** guards as a library of their own. It would rebuild the
vocabulary's reach and attributes from data to stay a peer.

## 2026-11-11: guards are data, folded for a reader

A guard's `:criteria` is a condition, or one per action. A condition may
test a parameter itself; `guards/fold` evaluates what the parameters it
is given decide, so the guards one reader is decided under are data. A
caller folds by parameters with few known values, so those guards are
one of a few it can check (`guards/check`) and plan for where its guards
and views are defined.

**Why:** a guard as a function of the action closed over the reader, so
no two readers' guards compared equal and the shape a read compiles for
had to be rebuilt from calls.

**Rejected:** every parameter bound in the store, none folded. One
compiled read would then serve everyone, but a rule's arms that cannot
hold for a reader stay in its query and in a list's union.

**Rejected:** folding a parameter whose values are data (the ids a
reader is a guest of). Every value of it is another shape, so plans are
made while serving and kept in a cache nothing bounds by meaning. Such a
parameter is bound whole as an `:in`'s values.

## 2026-11-12: a plan decides every position, then leaves out what is implied

`plan` treats every position where a view enters an entity as a decision
of its guard, and leaves out the ones `implied?` names: entered along
the containment from a position the same guard decides. `{:decide
:every}` keeps them all.

**Why:** which positions a guard decides is the rule; which of those
repeat an earlier decision is a saving. Written as one pass, a mistake
in the saving reads as part of the rule and admits silently. Apart, the
saving is one predicate with a stated reason, held to the unpruned plan
by a test.

**Rejected:** deciding every position always. A contained row inside a
relation would decide its container's rule once per row.

**Rejected:** decision keys numbered in the order a plan is walked. The
key is then a fact about the walk; a key from position and action is the
same in every plan of the view.

## 2026-11-11: guards are stated in parts, beside what they guard

Guards are data over the vocabulary, apart from the entity schemas, and
may be stated in parts that `guards/union` joins: an entity several
parts name is guarded by any of their arms. A caller states an entity's
rule where it declares the entity, and an arm that needs an entity
declared elsewhere where that one is declared.

This supersedes "authorization in the model" as rejected on 2026-10-28.
What that entry declined still holds: an entity schema says what a key
may hold and nothing of who may read it. What changed is that who may
read it is now a statement in the vocabulary's own words, which belongs
with the words.

**Why:** a rule is knowledge of the entity it guards (who a member is,
who administers what). Stated in one place apart from every entity, the
rules name attributes their file does not declare, and an arm reaching
across entities hides which of them depends on which.

**Rejected:** a guard as a property of the entity schema. An arm another
part gives could not be added without editing the schema it guards, and
the schema would say more than what a key may hold.

**Rejected:** parts joined by anything but `:or`. A part that could
narrow another's rule makes who is admitted depend on which parts were
joined; a rule narrower for some readers is stated in the criteria.

## 2026-11-13: a list is a selection inside what a rule admits

A rule says who may see an instance. A list a caller shows is usually
narrower: the instances the reader may see that also meet the caller's
own condition (the ones they own, the ones of one kind, the ones a
command could target). `admits` is the first half only; the caller's
`:where` is the second, and the two are joined with `:and`. A list is
never wider than its rule, and equals it only where the caller adds
nothing.

**Why:** lists that looked like a rule stated twice were often a rule
and a selection stated together. Read as two copies of one rule, the
selection reads as drift and gets "fixed" into showing more.

**Rejected:** a list form per rule (an action of its own for each
list). The selection is the caller's knowledge, not who may see what.

## 2026-11-11: a write is decided where it lands

A write is decided by the same guards as a read, as point reads of the
instances `guards/positions` names: a change on the instance changed, a
creation on the container it is created in, a move on the instance and
on the container it is put in. The caller names the action; the library
says where it is decided.

**Why:** a creation has no row for a rule to hold of, and a move leaves
one guard for another: admitted to the source alone, a reader could put
what they may edit where they may not. Deciding on the container asks
the guard that will decide every later read of what was written.

**Rejected:** a rule for the row a write would leave (a check of the
new values against the criteria). It needs conditions evaluated over a
value that is not stored yet, a second evaluator beside the store's.
What a reader may set is the change's to say (`change`), not a guard's.

**Rejected:** deciding a creation by the created entity's own guard,
with its attributes supplied. The same second evaluator.

**Bounds:** creating an entity nothing contains is decided by no guard.
Deciding a creation on its container says the reader may act on the
container; where creating in it is a rule of its own (who may found
something in a place they may not otherwise change), that rule is the
caller's command's, and the container's guard is not it.
The decision takes no lock on what its rule reads; a caller that needs
the facts to stay as decided locks them itself.

## 2026-11-11: a reference duplicating a path is not declared

A store may keep a direct reference to a distant container for speed (a
child holding its grandparent's id). The vocabulary does not declare it:
the container is reached through the parent references, and a store that
keeps the shortcut keeps it as storage.

**Why:** declared, it is a second route to the same entity, which a guard
reads as a crossing and decides twice, and which nothing in the
vocabulary holds equal to the path.

**Rejected:** declaring the reference the same as the path. That the two
agree is an invariant on the data, which the vocabulary cannot check.

## 2026-11-11: containment is declared

`:lexicon/parent` names the reference to the containing entity; it is
not inferred from the graph.

**Why:** an entity can hold several non-null references (a membership its
team and its person); which one contains it is a modelling decision,
as in UML's composition or an ER model's identifying relationship.

**Consequence:** a store may check a declared parent against its own
cascades; it never derives one.

## 2026-11-12: containment guards nothing unstated

An entity is guarded when the guards give it criteria, or state it as
contained (`{:contained true}`), which makes it its container's. An
entity the guards do not name is not guarded, whatever contains it, and
a view reaching it cannot be planned for a reader.

**Why:** a container's rule answers who may see the container. Whether
that is also who may see each thing in it is a separate fact about each
contained entity: true of a chapter in a book, false of one member's
private record in a team every member may see. Inferred from the parent
reference, the second kind is opened to everyone admitted to the
container, by a rule nobody wrote for it.

**Rejected:** every contained entity guarded by its nearest guarded
container unless it has a guard of its own. The default grants, and what
it grants widens silently when an entity is added to the vocabulary.

**Rejected:** attributes a container shows to whatever it contains
without deciding (`:upward`). It admits a reader to part of an entity
past its criteria, a second statement of who is admitted; a caller that
shows a container's name to a wider audience reads it apart from the
guarded view and says so there.

## 2026-11-11: a guard decides per row

A guard reached inside a relation is decided for each row reached, by its
own criteria. Nothing about the container stands in for it.

**Why:** the criteria are then the whole of what admits a reader, in a
read and in a list alike.

**Rejected:** an arm a guard declares as carried from a container (an
admin of a team admitted to every member, decided once on the team). It
is a second statement of who is admitted, true only while it implies the
criteria, and nothing held it to them: one written too wide admits a
reader the criteria refuse, silently, and only in reads through that
container. It also made a read two queries and a plan two plans.

**Rejected:** deriving such an arm. It needs proof that one condition
implies another.

## 2026-11-11: nil is a value; a nil parameter equals nothing

A literal nil is a value: `[:= k nil]` holds where `k` is nil, and
`normalize` reads an `:in` holding nil as that comparison. A parameter bound
to nil equals nothing, so `[:= k [:param p]]` never holds for it and its
`:not` always does.

**Why:** a reader with no id must never match a row with no owner, and
the list and the read must agree on every row.

**Rejected:** `IS NOT DISTINCT FROM` for parameters, which would let a nil
parameter match nil, and which an index cannot serve.


## 2026-11-13: an action of the root is decided at the root alone

A read can decide more than the action it is made under: a page that shows
a thing also wants to know whether its reader may edit it. `plan` takes
those as `{:of-root as}` and decides them on the root's guard only. The
action the read is made under is still decided wherever the view enters an
entity.

**Why:** "may this reader edit the team" is a question about the team. A
plan that decided it at every position asked instead whether they may edit
the org the team's view also shows, which is another question with another
answer, and it refused to plan at all where that entity's guard states no
such action.

**Rejected:** a view position naming the action it is read under. It makes
the view say who may read it, which a view never does.

## 2026-11-13: a normal form has one order, and a sure crossing is true

`normalize` sorts the members of an `:and` and an `:or`, so two conditions
with the same members are equal as data whatever order they were written
in. A caller comparing rules (does this rule carry that one as an arm?)
compares values and needs no prover.

It also folds `[:some k true]` to true where `k` is a reference that is
never nil: such a reference names an instance that exists, so "it reaches
some instance" says nothing. A store would otherwise read the referenced
entity to learn what the schema already says. A relation, or a reference
that may be nil, is left: whether a row is there is a fact.

**Rejected:** an implication check between conditions. Equality of
normal forms refuses some pairs that do imply each other, and says so by
throwing; a prover would be a second evaluator to keep right.

## 2026-11-17: a library of its own, under `lexicon.*`

Lexicon leaves the application it grew in and becomes a library three
projects share: a web application with a relational store, an agent
tool that runs on babashka and keeps append-only ledgers, and a
structural-modelling tool that reads vocabularies and views out of source
it never loads. Its namespaces are `lexicon.core`, `lexicon.changes`,
`lexicon.codecs`, `lexicon.conditions` and `lexicon.guards`.

**Rejected:** a single-segment `lexicon` namespace for the core, as it
was inside the application (`<app>.libraries.lexicon`). A single-segment
namespace compiles to a class in the default package on the JVM, and
tooling warns of it.

**Rejected:** a namespace prefixed by an organization or by the
application. Nothing in the library is theirs, and the prefix would be
the one domain name in it.

**Consequence:** the application keeps its copy until the two are
consolidated. What differs for a caller is listed in the entries below:
the requires, and nothing a caller's existing declarations say.

## 2026-11-17: two layers, the core and what faces a store

The core is `lexicon.core`: the vocabulary (attributes, entities with
identity, value shapes, references, containment, kinds) and views. It
requires only `malli.core`. Everything else is store-facing and written on
top of it: `lexicon.changes`, `lexicon.codecs`, `lexicon.conditions`,
`lexicon.guards`. A project with no store requires the core alone, and
loads none of the rest. A test reads the `ns` forms and holds the
direction.

This supersedes "three namespaces, one library" (2026-11-11) as to what is
in the first namespace: changes and codecs have left it. What that entry
said of conditions and guards holds.

**Why:** one consumer has no store at all, and another only reads
declarations. In the application, views are the proven part (90 declared
in 26 namespaces) and `change` had no caller; the least proven part was
in the namespace everything requires. The codecs brought `malli.error`,
`malli.transform` and `malli.util` to every consumer, for a boundary only
a store has.

**Rejected:** changes in the core, as the write half of what a view is
the read half of. The symmetry is real, but a change is defined by what a
store can set, and nothing without a store has a use for one.

**Rejected:** codecs in the core, for a project that reads plain data
from a file. `decoder` works over any view, and such a project may
require `lexicon.codecs`; it is the default that is at issue, and a
project validating EDN it wrote itself needs no decoding.

**Rejected:** moving the decision (`'(k {:holds c})`) and a relation's
`:where` out of `view`, so that the core would hold nothing a store
gives meaning to. Both are carried as data and interpreted by nothing in
the core; taking them out would need a second view compiler in the
store-facing layer, or a hook for one.

**Rejected:** one facade namespace re-exporting everything under the old
names. It would require every layer, which is the thing the split is
for.

**Consequence:** `encoder` names a change's entity in its error, so
`lexicon.codecs` requires `lexicon.changes`. Among the store-facing
namespaces the direction is: changes and conditions on the core, codecs
on changes, guards on conditions.

## 2026-11-17: a value shape is a marked map with no id

What has no identity is declared as a value shape: a Malli `:map` with
the map property `{:lexicon/value true}` and no id key. Its keys are
qualified in one namespace, its name, and are attributes of the
vocabulary exactly as an entity's are (`attribute-of` answers for them,
a view selects them). It is in the same list `vocabulary` takes.

- It may hold values, derived values, kinds, and references to entities:
  a ledger line names what it is about by id.
- Nothing refers to it (`:lexicon/ref` to one is refused), and it has no
  `:lexicon/parent` and no `:lexicon/many`. It is contained the way Malli
  contains any schema: nested in the attribute that holds it, directly or
  under `:maybe`, `:vector` and the like. The vocabulary describes that
  attribute as embedding it (`:embeds`), and refuses a nested value shape
  that is not, form for form, one in the vocabulary.
- A view may be rooted at one, read an entity's attribute through its
  reference, and nest that reference. An attribute embedding one is
  selected whole.
- Conditions are normalized, read and decided over one. A change and a
  guard refuse one.

This leaves "an entity's id is `<name>/id`" (2026-10-28) as it was:
entities keep their identity and stay first-class. The id key still says
"entity"; the marker says "deliberately none".

**Why:** two of the three consumers hold mostly value-shaped data
(typed ledger entries, structural facts), and an entity had to have an
id, so none of it could be in a vocabulary. Their attributes are words of
the domain all the same.

**Why a marker, and why on the map:** a map with no id key is otherwise
what an entity with a misspelt or forgotten id looks like, and it is
still refused. And a tool reading source recognizes a value shape from
the form alone. "Has no identity" is a fact about the whole shape with no
standard spelling in Malli, so by the library's own rule it is a
`:lexicon/*` property; the map's properties are where Malli puts a fact
about the map.

**Rejected:** a function (`value-shape`, a second argument to
`vocabulary`, a separate list). A helper for what a property says, and
invisible in the form.

**Rejected:** any map without an id key is a value shape. An entity
whose id was left out would silently become one.

**Rejected:** naming the shape in the marker (`{:lexicon/value
:address}`). The keys' namespace already names it, as it names an
entity; the same reasoning as "a separate marker for ids" (2026-10-28).

**Rejected:** a marker on entities as well (`{:lexicon/entity true}`),
for symmetry and for a tool. The id key already says it, and every
existing entity would need editing to say it twice. What a tool lacks is
not which maps look like entities but which are in the vocabulary, and
the list `vocabulary` is given says that. Kept open: see
OPEN-QUESTIONS.md, "Declarations a tool can find from source".

**Rejected:** a property on the holding attribute (`{:lexicon/holds
:address}`). Malli already spells "this value is that shape" by nesting
the schema; the property would be a second statement of it to keep
equal.

**Rejected:** identity made optional for all, one kind of declaration
with or without an id. References, relations, containment, changes and
guards all rest on an entity being something one can name again.

**Rejected, for now:** a value shape as the target of a relation, or
with a parent (the lines of a ledger as a relation of what they are
about), and a view selecting part of an embedded value shape. Each is a
real use with no caller yet; see OPEN-QUESTIONS.md.

## 2026-11-17: the vocabulary and a view read back as plain data

`describe` gives the whole vocabulary as plain data: each entity with its
id, parent and attributes, each value shape with its attributes, every
attribute with its kind (`:stored`, `:derived`, `:ref`, `:many`), its
schema as a form, and what the kind adds (reference target, parent,
nullability, join and cardinality, derivation, kinds, embedded value
shapes). `describe-view` gives what a view reads: its root, every
attribute selected at any depth, the references crossed without being
selected, the entities reached, and the item tree.

**Why:** what was there did not add up to it. `graph` gives entities,
parents, kinds and one edge per reference, and no attribute that is not a
reference. `entities` and `attribute-of` give everything, as Malli schema
objects under the library's internal kind names. `items-of` gives a
view's tree, in which the entity a nested reference reaches is not
written and the attributes have to be collected by walking. A tool had to
know the insides to assemble the rest.

**Rejected:** extending `graph` with attributes. Its value is pinned
whole by its tests and may be compared whole by a caller; it stays what
it was, the entity graph.

**Rejected:** the internal kinds (`:value`, `:reference`, `:relation`)
as the kinds described. `:value` covers stored and derived, which a tool
drawing state needs apart (principle 3), and collides in name with a
value shape. The internal descriptions are unchanged.

**Rejected:** a registry of every view declared, so that a tool could
ask for all of them. See "an ambient registry", rejected 2026-10-28; a
caller that wants its views listed holds them in a collection.

**Bounds:** the description is EDN as far as the declared schemas' forms
are. A schema holding a function object (`[:fn f]`) has a form that does
not read back.

## 2026-11-17: no aggregates, contexts or context maps in the library

Lexicon declares no aggregate, bounded context or context map, and will
not. This settles the open question "Aggregates".

**Why:** each is a statement about which code touches what: which
commands write an entity together, which namespaces speak which part of
the language. Lexicon knows the words and what a view reads; it refuses
to know code (it has no registry of views, and never sees a caller). A
tool that reads both the declarations and the code derives them, and one
of the consumers already produces a context map from the views and the
namespaces that declare them. Declared in the vocabulary as well, an
aggregate would be a second statement of what the code already says, to
be kept equal to it by hand.

**Rejected:** `{:lexicon/aggregate e}` on an aggregate's members, as the
open question proposed. What it was to give (table ownership, a ratchet
on writes crossing aggregates, a context map, checks on merge and
erasure) is either the store's or a reading of code against the
vocabulary, and `describe` and `describe-view` give such a reading the
facts.

**Consequence:** `:lexicon/parent` keeps its one meaning, "contained
in". It is not a consistency boundary, and nothing in the library reads
it as one.

## 2026-11-17: babashka as well as the JVM

Every namespace loads and the whole test suite passes on babashka and on
JVM Clojure. The oldest Malli supported is 0.16.4, which is what
babashka projects pin today; the suite also runs against a current one.

**Why:** one consumer runs on babashka only.

**Consequence:** nothing in `src/` uses host interop, and nothing
requires more of Malli than 0.16.4 has. The port needed no change for
this: the library as it stood already passed.

## 2026-11-17: where aggregates are stated is not this library's to say

This narrows "no aggregates, contexts or context maps in the library".
What that entry decided holds: the core declares none of them. What it
went on to say does not: that a tool reading the code *derives* them, and
that a declared aggregate would only restate what the code says.

**Why:** an aggregate may well be a modelling decision somebody states,
as containment is (see "containment is declared"), and not only a reading
of code. Whether it is declared in a layer built on this vocabulary,
derived by a tool, or both, is that layer's question. The core's part is
to stay out of it and to give such a layer the facts (`describe`,
`describe-view`).

**Rejected:** naming the layer or the tool here. The core knows no
consumer.

## 2026-11-17: Lexicon declares and never evaluates

The library is the declarations only: attributes, entities, references,
containment, kinds, value shapes, views, and all of them read back as
plain data (`describe`, `describe-view`, `graph`, `reach`, `root-of`,
`items-of`). It checks that a declaration is well-formed over the
vocabulary. It reads no value, decides no condition, encodes nothing and
writes nothing.

Removed from the library: `lexicon.changes`, `lexicon.codecs`,
`lexicon.conditions` and `lexicon.guards`, with their tests. They stay in
the application they were written in, built on this vocabulary.

This supersedes "two layers, the core and what faces a store" (earlier
today): there is one layer here, and the other is not shipped. Every
entry above about changes, codecs, conditions and guards stands as the
history of that layer and no longer describes this library.

A view still carries a condition, in a relation's `:where` and in a
decision (`'(k {:holds c})`), as opaque data. The library checks where
one stands and nothing of what it says: it does not check that a carried
condition is well-formed. Whoever evaluates it defines its language and
checks it.

**Why:** the second and third consumers need the declarations and
nothing else: one reads them from source to draw a domain, one declares
value-shaped data and has no store. The store-facing parts have exactly
one consumer, the application, and one of them (`change`) had no caller
even there. Shared, they would be changed in one place for the one
project that uses them and carried by two that do not.

**Rejected:** shipping them as an optional layer in the same library, as
decided earlier today. Nobody but the application would load it, so the
library would hold, test on two platforms and version code with one
user; and "optional" still makes its notation (the condition language)
part of what Lexicon is taken to mean.

**Rejected:** a second library for the store-facing layer now. It is the
right shape if a second store-backed consumer appears; until then it is
a repository with one user.

**Rejected:** taking `:where` and the decision out of `view`, so that the
library would not even carry a condition. The application's views use
both, and a view that could not hold them would force it to keep a
second view compiler. Carrying costs the library nothing it has to
understand.

**Rejected:** checking a carried condition's shape here "just a little"
(that it is a vector, that its attributes exist). That is the start of a
condition language, with one half of its definition in each of two
places.

**The namespace stays `lexicon.core`**, though it is now the only one.
The library is called Lexicon; `lexicon.core` is how a Clojure library of
that name spells its one namespace. A single-segment `lexicon` was
rejected earlier today for a reason that has not changed (a class in the
default package on the JVM, and tooling that warns of it), and a layer
built on the vocabulary elsewhere can take a sibling name
(`lexicon.conditions` in its own artifact, or its application's prefix)
without the library moving.

**Consequence:** nothing in the core depended on what was removed. The
core's own tests required none of it; three tests of value shapes under
conditions, changes, guards and codecs went with the namespaces they
tested. That `change` and a guard refuse a value shape, and that a
condition can be read over one, are now facts about the application's
layer for it to restate when it adopts value shapes.

## 2026-11-19: the attributes are a Malli registry

**Decision:** `registry` gives the vocabulary's attributes as a map from
each key to the schema it was declared with. Merged over Malli's own
schemas it makes `:shelf/id` a schema, so a function signature can be
written in the vocabulary's words: an attribute where one value passes, a
view where a shape does (`[:=> [:cat :shelf/id] ShelfLabel]`).

**Why:** the attribute is the unit of meaning (principle 1), and until now
only a view could carry one into a signature. A function taking one id had
to say `:int`, which is the storage of the word and not the word. A tool
reading signatures (fukan does) can tell which function takes and gives
which attribute only if the signature names it.

**It is still only declaring.** The registry is the declared schemas under
their keys. Lexicon installs nothing: the caller merges the map and passes
it to Malli, as it passes any registry. No global registry is touched.

**Rejected:** a reference's attribute standing for the entity it refers
to. Its schema is that of the id it holds, as declared; what is read
through a reference is a view's to say.

**Rejected:** a `signature` constructor of Lexicon's own. Malli's `:=>`
already is one, and principle 6 is no notation of its own.

## 2026-11-19: a view has a name, and the name is a qualified keyword

**Decision:** `views` declares views by name: a map from a qualified
keyword to a selection. `registry` takes such maps beside the vocabulary,
so a signature is written wholly in words: `[:=> [:cat :shelf/id]
:desk/shelf-label]`.

**Why:** a view held in a var has the var's name, and that name means
something only where the var is in scope. A design written about the code
cannot require the code, so it could name a view only by the var's short
name, and two views called `Summary` in two namespaces were then one name.
An attribute never had this problem: its key is its whole identity
wherever it is written. A view now has the same kind of identity, and one
rule covers both: a qualified keyword in a schema is a word of the
vocabulary, the whole keyword is its name.

**The namespace says which.** An entity's or a value shape's namespace
holds its attributes, a closed set. A view is named in any other
namespace, the use that takes it (`:desk/…`), and `views` refuses a name
in a shape's namespace. Reading `:shelf/label` or `:desk/shelf-label`,
one can tell an attribute from a view without looking either up.

**Still only declaring.** `views` returns a map. Whoever needs the words
resolvable at load time (Malli's function schemas are built when the
function is defined) installs the registry; Lexicon touches no global.

**Kept:** `view`, and a view held in a var. A view spliced into another,
or nested under a schema, is still a schema and needs no name.

**Open:** whether the namespace of a view's name should be checked against
anything (a module, a context). Lexicon has no knowledge of code, so not
here.

## 2026-11-19: a second namespace installs the words

**Decision:** `lexicon.install` makes a vocabulary's attributes and named
views resolvable in Malli's default registry: `vocabulary!` once, `views!`
per namespace declaring views, `view` to get an installed one by name.

**Why:** a signature written where a function is defined
(`malli.experimental/defn`) is built into a schema at that moment, against
the default registry; no options map can be passed. Every program writing
its signatures in the vocabulary's words needs the same few lines of
mutable registry, and written per program they would differ.

**The core is unchanged.** `lexicon.core` still requires only `malli.core`,
installs nothing and does not know this namespace exists. A program
passing a registry explicitly never loads it. The 2026-11-19 statement
that Lexicon touches no global now reads: the core touches none.

**It is not evaluating.** Nothing here reads a value, decides a condition
or writes anything a program stores.

**One vocabulary per process** is what a default registry means. Installing
a second merges its attributes over the first; nothing checks that they
agree.

## 2026-11-19: several vocabularies, one owner per name, references between them

**Decision:** `vocabulary` takes `{:name k :uses [vocab ..]}`. A vocabulary
sees its own shapes and those of the vocabularies it uses, directly: a
reference may name an entity of one, an attribute may embed a value shape
of one, a view may read through such a reference. A shape's name belongs
to one vocabulary; declaring a name a used vocabulary declares throws, and
`lexicon.install` refuses a shape a differently named vocabulary already
installed.

**Why:** a vocabulary expresses one domain, and a system has more than
one. How a request is handled is a domain in its own right, with many
readers each needing part of a request, and it does not care whether the
request is about a customer or a card. Seen from there the request is an
entity with views like any other. One vocabulary holding both would be two
languages in one, and a second system could not take the request-handling
one without the first system's business.

**Same name, same thing.** A qualified keyword is one word wherever it is
written, in whichever vocabulary. Collisions are refused, never merged.
Prior art is consistent on this (Clojure spec's registry, Datomic idents,
RDF names): identity is the whole name and a namespace has one owner.

**References first; no aliases.** A second name for one entity (UML's
element import with an alias, Datomic's second ident) is sound, since the
entity keeps one owner and one definition, but it costs the property that
a keyword read alone tells what it is. Declaring two separately defined
things the same (`owl:sameAs`) is the documented failure and is not
offered. What cannot be said by a reference is found by using references
first.

**Direct, not transitive.** A vocabulary does not see what the ones it
uses use in turn; it names each vocabulary whose words it writes.

**A longer namespace for a vocabulary meant to be shared.** A shape's name
is still the namespace of its keys; `:web.request/id` makes the entity
`:web.request`. Nothing new was needed.

**Open:** a vocabulary shared between systems cannot refer to an entity of
any one of them, so "the request's principal is this system's customer"
has to be said by the system. With references only, that takes an entity
of the system's own holding both references.

## 2026-12-13: verdict, the evaluating layer, lives beside the library while it is an experiment

**Decision:** `verdict/` is a module of its own in this repository: its
own `deps.edn` and `bb.edn`, namespaces `verdict.*`, depending on Lexicon
by `:local/root ".."`. It evaluates what Lexicon declares, and adds
OPERATIONS and INVARIANTS as declarations over the vocabulary:
- the meaning of a condition, and whether one is well-formed;
- operations and invariants as data, checked against the vocabulary;
- operations drawn from the world;
- a harness that holds a system to its declared operations;
- coverage reported in the declarations' terms.

**The library is unchanged.** `lexicon.core` still declares and never
evaluates. It is on no path verdict is not, and the layering test now also
fails if anything under `src/lexicon` requires a `verdict.*` namespace. The
rule "a change that needs evaluation belongs outside this repository" now
reads "outside the library": in `verdict/`, or further out.

**Why here, for now:** verdict is an experiment, and its first consumer,
nido, is a single program. Developing it beside the vocabulary lets the two
move together while verdict's form settles. The 2026-11-17 decision that
Lexicon declares and never evaluates is not reversed. The decision is only
where the evaluating layer is kept while it is young.

**Revisit when:** verdict's declaration form has held for a second
consumer, or a release of Lexicon would have to carry verdict along. Then
it moves to its own repository, or its declarations (operations,
invariants) are judged part of the vocabulary and move into the core as
declarations alone.

**Where verdict came from:** the condition language is the one removed on
2026-11-17 (rev cf175b5fb13d), read over a world rather than over a value
pre-read along `reads`. It is extended with what declaring nido's core
operations needed:
- crossing into an embedded value shape;
- attribute paths as operands;
- `:at-most`;
- `:before`;
- `:+`;
- `:each-before`.

The declaration form and the harness are the ones the operations
experiment in nido used, and they are recorded there
(`experiments/operations/FINDINGS.md`).

**Rejected for now:**
- Conditions written into the core's declarations (`:lexicon/requires`).
  It would make the library carry the meaning of a condition it does not
  evaluate.
- A separate repository, before the form has settled.

## 2026-12-13: a run's weights are the run's, not the operation's

Nido's run had to repeat operations in `:operations` to reach a job that is
asked, answered and resumed, because every operation was looked at
equally. A spec now carries `:weights`, `{operation-name positive-int}`,
checked against the operations, and a run looks at each operation in
proportion to it.

**Why on the spec, not `:operation/weight`:** an operation's declaration
says what may be done to the domain, and it is read as such (fukan reads
it from source). How often a test run looks at it is a choice about one run,
and two runs over the same declarations may want different ones. So it is
kept off the declaration, like the seed and the case length.

**Rejected:** a weight on the declaration; any number as a weight. An
integer keeps the choice an engine's `pick`, so no engine needs a second
function.

## 2026-12-13: `:before` through a single embedding

A value shape embedded once in an entity is found before through the same
key of the same entity, so `[:before k]` and `:each-before` now read there.
Nido had written a review claim's checks at the workstream level only
because this was refused.

**Where it stops:** a value in an embedded collection has no before,
because nothing says which element it was (position is no identity). An
operation's input has no before either, since it did not exist. Both stay
problems that `verdict.condition/problems` names.


## 2026-12-13: a case says where it ended, and a run can fold its steps

Nido's coverage floor ran 400 cases and then replayed each trace to read
the state it ended in, so the floor test cost twice the run. `run-case` now
returns the case's final `:state` and `:world` (the state before a step
whose check failed, since the case goes on from there), and `run` takes
`:observe {:init v :step f}`: `f` folds every step of a case, each `step`
result with its drawn `:op` and `:input`, into that case's `:observed`, which
`run` returns in case order.

**Why a fold over steps, not a predicate over the final state:** a milestone
can be passed and left again (a job that asked, then failed), and the final
state no longer shows it. A fold sees every step, and a caller that wants
only the end reads `:state` from `run-case`, or ignores all but the last
step. It is data in, data out, and costs nothing when absent.

**Rejected:** returning every case's states from `run` (the memory of a
long run for a question most callers do not ask); a second, observing kind
of run.

## 2026-12-14: a stored reference to many, and multiplicity on references

A reference to many is spelled as Malli spells many: `:lexicon/ref` on an
entry whose schema is a collection of ids (`[:set :int]`, `:vector`,
`:sequential`). It is described as `:refs`, is an edge of the graph marked
`:many? true`, may be nested in a view (a vector of what it names), and is
never reached through, as only a reference to one is. It may not be a
parent. This answers OPEN-QUESTIONS.md "A stored reference to many": an
ask binding a set of calls now says so on the ask.

Any reference may carry its multiplicity: `:lexicon/card [lo hi]`, how
many values one entity holds, and `:lexicon/inverse [lo hi]`, how many
entities hold one target, `hi` a number or `:n`. `:lexicon/while` says
when they apply and is a condition, carried as written. The library checks
their shape (`lo` natural, `hi` positive or `:n`, `lo` not above `hi`), that
only a reference has one, and that a reference to one holds at most one
value. What a multiplicity means, and which ones say anything, is for
whoever evaluates it (verdict compiles them to invariants).

**Rejected:** a marker of its own for "many" (`:lexicon/refs`). The schema
already says the value is a collection; a second statement would have to be
kept equal to it.

**Rejected:** Malli's own `[:set {:min 1} :int]` for the bound. A bound
may hold only while a condition does (a waiting hold waits for a copy or
more, a collected one for none), and Malli's would refuse every value
outside it. An inverse bound has no Malli spelling at all.

## 2026-12-14: a lifecycle is a property of an enumerated attribute

`:lexicon/lifecycle {:initial #{..} :edges {from #{to ..}} :terminal #{..}}`
on an attribute whose schema is an `:enum`. Every state named is one of the
enumeration's values, `:initial` is not empty, and no terminal state has
an edge out; anything else is refused where the vocabulary is built. One
lifecycle per attribute, and lifecycles are never composed: an entity with
two moving parts has two attributes.

**Why on the attribute:** what moves is a value, and its states are the
values it may hold. Declared apart, the states would be a second list to
keep equal to the enumeration.

**Rejected:** named states defined by conditions (a "free" state that holds
when no claim does). No domain needed one that an attribute could not
hold, and a state that is a condition is one more thing carried unread.

## 2026-12-14: behaviour is declared beside the entity whose lifecycle it moves

What may be done with the words is declared in the vocabulary's source,
one literal map per entity (`{:lexicon/behaviour :copy ..}`), holding its
queries, requirements, invariants, actions, consequences and obligations.
Actors (`{:lexicon/actor ..}`) and scenarios (`{:lexicon/scenario ..}`) are
literal maps of the domain. `domain` takes a vocabulary and them, with the
named views actors see and the named value schemas inputs draw from, checks
them and keeps them as written; `describe-domain` reads all of it back as
plain data, each declaration with the entity it is beside. This answers
OPEN-QUESTIONS.md "Where operations and invariants are declared": in the
vocabulary's source, read by Lexicon, meant by whoever evaluates them.

**What is checked is the words, never a condition.** The library checks
that every word named in a structural slot exists (an effect's attribute,
a created entity and its attributes, an input's entity or attribute, a
move's lifecycle, states and edge, a trigger's action, state or entity, a
requirement called and how many arguments it takes, an actor, an action
an obligation, promise or scenario names and the input keys given it, a
view an actor sees, a query an attribute is derived by), that a
`[:schema s]` compiles over the vocabulary's words, and that each
declaration has its shape. It throws once, with every problem found. Every
condition (`:where`, `:holds`, `:violation`, `:whenever`, `:then`,
`:lexicon/while`) is carried as written; that one names an attribute that
does not exist is the evaluator's to say. This keeps the 2026-11-17 rule:
the library checks where a condition stands and nothing of what it says.

**Namespaced where it is the library's, plain where it is an item's.** The
key that says what a map is (`:lexicon/behaviour`, `:lexicon/actor`,
`:lexicon/scenario`) and the keys of a behaviour are `:lexicon/*`, so a
tool reading source recognizes one by its form, as it does a value shape.
Inside, an item's keys are plain (`:name`, `:by`, `:requires`), as Malli's
properties are: a qualified `:action/name` would be read as an attribute of
an entity called `action`.

**Requirements and queries are named by symbols**, because they are called
in clause position (`(copy/on-the-shelf ?c)`), and are separate names:
a query and a requirement may share one. Actions, consequences,
obligations and invariants are named by qualified keywords.

**Time is the clock's.** A domain may name a `:clock`, an attribute of
the vocabulary holding the time now. It then has the action `:time/passes`
without declaring it, so a scenario can let time pass and a `[:passes ?e
attribute]` trigger has something to be read against. Which entity holds
the clock, and how far time moves in a step, is the evaluator's.

**Rejected:** behaviour in the entity's own map properties. The schema
would say more than what a key may hold, and its conditions, being
symbols, would force the whole schema to be quoted.

**Rejected:** checking a condition's attributes "while we are at it". It
is the start of a condition language with half its definition here.

## 2026-12-14: a derived attribute may be a named query

`:lexicon/derived` takes, besides the attributes of the same entity it is
computed from, the symbol of a query of the domain, `(q ?self ?value)`.
The query may read anything, across references. `domain` checks that the
query exists and takes two parameters; `describe` gives it as `:query`.
This answers OPEN-QUESTIONS.md "A derived attribute reading through a
reference": a reader of `:derived` that needs the reads across a reference
reads them from the query.

**Rejected:** widening the attribute list to paths. It is a second,
weaker query language beside the one the domain's conditions are written
in.

## 2026-12-14: an input names the domain's values directly

An action's input is `[[key ?var domain] ..]`, and a domain is one of
`[:ref e]`, `[:maybe-ref e]`, `[:mint e]` (an entity the action creates),
`[:refs e]` (a set of ids), `[:pairs e]`, `[:one-of attribute]` (a value
the world holds for it), or `[:schema s]`, where `s` is a Malli schema over
the vocabulary's registry and the domain's named values. So an input that
carries a copy's due date is `[:schema :copy/due]`, the attribute itself,
and no schema is copied. This answers OPEN-QUESTIONS.md "An input key that
is a domain attribute", and supersedes verdict's inputs as value shapes
(verdict/README, 2026-12-13): an input key is the action's, not a word of
the vocabulary.

**Rejected:** inputs as value shapes. Each action needed a shape of its
own whose keys copied attributes' schemas, and nothing kept them equal.

## 2026-12-14: verdict's conditions are Datalog

**Decision:** a condition is a vector of Datalog clauses in Datomic's
notation, over the world `{kind {id {attribute value}}}`: patterns,
predicates, functions, collection bindings, `not`, `not-join`, `or`,
`or-join`, `missing?`, and the domain's named queries as rules
(`verdict.query`). It replaces verdict's focus language (`verdict.condition`,
removed), and supersedes the 2026-12-13 account of where that language came
from.

**Why:** declaring nido's domain needed joins across entities, a case
per labelled outcome and an effect for each binding of a condition. The
focus language had none of them, and growing them would have made a
language of our own larger. Datalog is a standard notation, and a reader
who knows Datomic reads it. An attribute holding nil is no fact and a
collection is one fact per element, so the two-valued meaning of nil stays.

**What the library does with one is unchanged:** Lexicon carries every
condition opaque (2026-12-14, "behaviour is declared beside the entity").
`verdict.model/problems` is where a condition's words are checked.

**Rejected:** keeping the focus language beside Datalog for the simple
conditions. Two notations for one thing.

## 2026-12-14: an action is a guard and an effect, and the whole world is compared

**Decision:** an action has no `ensures`. Its guard (`:where`,
`:requires`, the `:moves`' from-states) says when it is admitted; its moves
and effects compute the next world, which verdict compares with the
system's, attribute by attribute, over every entity kind. Entities the step
created under ids the system chose are matched to the model's by content:
the diff is empty when some bijection per kind makes the worlds agree. An
id the step's input minted is the system's to keep. Renaming is typed by
the vocabulary, so ids that coincide across kinds stay apart. This answers
OPEN-QUESTIONS.md "Frame conditions": what an action does not write must
not change, because the whole world is predicted.

**Why:** an `ensures` says what changes and never what does not, so a
system changing more than it declared passed. Predicting the world closes
that without a second declaration of a footprint.

**Where it stops:** a value the model cannot predict (a time the system
reads from its clock, an id inside a value) is compared for presence and
shape only, when the run names it under `:compare {:opaque ..}`. The
search for a renaming is bounded; past it, the diff is read under the best
pairing by content, which may name a difference a better pairing would not.

**Rejected:** a declared frame per action. The world diff makes it
unnecessary, and a frame is one more thing to keep in step with the effect.

## 2026-12-14: a promise is the actor's, honoured and counted, never checked

**Decision:** what an actor promises is `:assumes` on the actor,
`{action {:doc .. :holds clauses}}`. Generation never draws an action whose
promise does not hold, a shrunk trace in which one is broken is no trace
(`replay` answers `{:invalid step}`), and a run counts, per promise, the
admitted steps it held for. The system is not held to it. This answers
OPEN-QUESTIONS.md "Should a system be held to its actors' promises?": no.

**Why:** a promise is about the world outside the system (a carrier
reports a delivery only when one happened). The system cannot know whether
it was kept, and making it check would move the outside world's rules into
it. Counting it says whether a run ever exercised the promise at all.

## 2026-12-14: the refusal reason is exact

**Decision:** the checks run in the order the system is held to: the
action's `:where`, its requirements in the order listed (a group's members
in theirs), the named outcome, that outcome's requirements, the moves. When
the system refuses, its reason must be the `:refusal` of the first check
that fails, whenever every check before it is decided and that check names
a reason. Otherwise any reason passes.

**Why:** two refusals with the same outcome and different reasons are
different behaviour to whoever acts on the reason. Declaring the order is
what makes the reason predictable, and it is the order a `decide` function
is written in.

**Rejected:** requiring only that the system's reason be one of the
failing requirements'. It passes a system that checks in a different order
from the one the declarations say.

## 2026-12-14: an actor sees Lexicon's views

**Decision:** what an actor sees is a list of named Lexicon views
(`:sees`). Verdict adds no primitive for it: the actor page lists each view's
attributes, as `describe-view` gives them.

**Why:** a view already says which attributes, through which references, a
reader is given. A second notion of what an actor sees would drift from it.

## 2026-12-14: verdict's next version — what changed for a caller

Verdict is rebuilt on the domain declarations of 2026-12-14. A spec is
`{:domain d :adapter a}` with optional `:time`, `:weights` and
`:compare`; `:vocab`, `:operations` and `:invariants` are gone, as are
`verdict.condition`, `verdict.operation` and `verdict.coverage`. A trace's
step is `{:action :input}` (was `:op`).

**The adapter is unchanged** in its keys and their arguments. `:enact`
receives the action as `describe-domain` gives it, so a caller dispatching
on `:operation/enacts` now reads its own key from the action's map, where
Lexicon keeps any key it does not name.

**Each failure is reported at the step that brings it about.** An
invariant violation, a system violation or an inconsistency that already
held before a step is not reported again, so one defect is one failure, and
a run's distinct failures are its defects.

**A refused draw is for a reason picked uniformly** among those the
candidates are refused for, so a refusal that needs a rarer world is reached
as often as a common one.

**Kept:** the engine, weights on the run, `run-case`'s `:state` and
`:world`, `:observe {:init :step}`, `verdict.test-check`.

## 2026-12-14: verdict looks for what a run has not reached

**Decision:** generation is guided by novelty, by default. A run keeps the
keys its steps reached (admission, execution and world keys; see the
README's "Rare paths") and carries them from case to case. `:explore-pct`
(25) of steps first look for a step that reaches an unseen key, at a bounded
cost (`:explore-admissions` 60 admissions, `:explore-executes` 6 executions
on the model). Each case also draws its own share of owed steps
(`:owed-spread`). Shrinking replays past a failure other than the one being
shrunk, so a trace that met two defects shrinks to the one asked about.

**Why:** drawn uniformly, a path that needs several rare steps in a row is
reached in almost no case: the toy shop's double packing needs an order
packed and still placed when a second packing is drawn, and was caught only
with a hand-written weight profile. Novelty catches it with the defaults
(`novelty-reaches-the-rare-path`). A profile is the caller's guess at where
the rare paths are; the keys are read off the declarations, so they follow
the domain as it changes.

**Rejected:** following a novel step with a wider look on every step after
it (it cost three to six times the run time for no gain measured on nido's
domain); keeping a corpus of prefixes that first reached a key and starting
later cases from them (Go-Explore's return; no gain measured); scaling an
action's weight by how seldom it was admitted (it draws the actions that
undo a rare state as often as the ones that make it).

**Limit:** a path that needs several rare steps in a row, each of which most
other actions undo, is still rare. In nido's domain (some seventy actions),
two paths are reached in none of 2000 cases: an ask binding the calls of
two units' jobs (both asked, neither call settled), and a unit held while
an ask binds its job's call. Scenarios cover both. Reaching them by default
needs search aimed at a named state, which this does not do.
