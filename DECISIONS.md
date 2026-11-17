# Lexicon: decisions

Newest last. Each entry says what was decided and, where the choice was
real, what was rejected and why. An entry that turns out wrong is
superseded by a later one that cites it, never edited away.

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

