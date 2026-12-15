# Verdict

Verdict evaluates what Lexicon declares. Lexicon says what a domain's
words are, and carries its behaviour beside them: requirements, actions,
consequences, obligations, invariants, actors and scenarios
(`lexicon.core/domain`). Verdict gives all of that its meaning, executes
it, and holds a system to it with generated steps.

It is kept in Lexicon's repository while it is an experiment, as a module
of its own (DECISIONS.md, 2026-12-13). Lexicon never requires it. Like
Lexicon it runs on JVM Clojure and on babashka, against Malli 0.16.4 and
newer.

## Principles

1. **The declarations are Lexicon's.** Verdict reads a domain back through
   `lexicon.core/describe-domain` and declares nothing of its own, except
   for one run: the clock entity, weights and how worlds are compared.
2. **A condition is Datalog.** Datomic's notation, over the world: a vector
   of clauses. Lexicon carries every condition opaque; verdict is where one
   means something.
3. **An action is a guard and an effect.** The guard (`:where`, the
   requirements, the moves) says when it is admitted; the effect says what
   the next world is. Verdict predicts the whole next world and compares
   it with the system's, so what an action does not write must not change.
4. **The system's refusal is exact.** The requirements are listed in the
   order the system checks them, and when every check before the first
   failing one is decided, the system's reason must be that one's.
5. **A promise is the actor's.** An actor's `:assumes` is never checked
   against the system: generation honours it, and a run counts it.
6. **The engine is a choice.** Randomness comes from an engine of two
   functions. Shrinking is verdict's own and deletes steps, so no engine's
   encoding is shrunk.

## Conditions

```clojure
[?o :order/status :placed]              ; a pattern: entity, attribute, value
[?o :order/address ?a]                  ; a value is read whole …
[(get ?a :address/city) ?city]          ; … and taken apart with a function
[(< ?q 9)]                              ; a predicate
[(inc ?q) ?q2]                          ; a function, its result bound
[(identity ?os) [?o ...]]               ; a collection, one binding per element
[(missing? ?o :order/shipped-to)]
[(compare ?a ?b) ?n] [(< ?n 0)]         ; two values of one kind ordered: a chain of distinct ids counts
(not [?l :line/order ?o] [?l :line/status :live])
(not-join [?o] ..)  (or ..)  (or-join [?o] ..)  (and ..)
(order/placeable ?o)                    ; a named query, as a rule
```

The world is `{kind {id {attribute value}}}`. An attribute holding nil is
no fact, and one holding a collection is one fact per element. An entity
is `[?e :<kind>/id ?id]`. A string or number in the entity position is an
id. A predicate or function given an unbound variable is an error, never
false. `verdict.query` is the language; `query`, `q`, `holds?`.

## What the declarations mean

The notation is Lexicon's (its README, "Behaviour"). Verdict reads it so:

- **Admission.** An action is admitted when its `:where` binds (exactly
  once), each requirement in `:requires` holds, in the order listed (a
  group's members in theirs), a named outcome's `:where` binds for an
  action with `:cases`, that outcome's requirements hold, and every
  `:moves` starts from a state it declares. The reason for a refusal is
  the `:refusal` of the first check that fails: a requirement's own, or
  the action's for its guard, its outcomes and its moves.
- **Execution.** The moves, then the effects, all reading the world
  before the step: `[:set e a v]`, `[:add e a v]`, `[:remove e a v]`,
  `[:retract e a]`, `[:move e a [from to]]`, `[:create ?e kind attrs]`,
  `[:delete e kind]`, `[:for-each clauses effects..]`, `[:when clauses
  effects..]`. A `[:create _ ..]` or `[:create ?new ..]` with `?new`
  unbound creates an entity under an id the model makes up; the system
  chooses its own, and the worlds are compared up to that renaming.
- **Consequences.** An action's events (`[:completed action {..}]`,
  `[:becomes ?e attr state]`, `[:created ?e kind]`, `[:passes ?e attr]`)
  set off every consequence they trigger, in `:order`, each once per
  binding of its `:where`, depth first: a consequence's own events set off
  theirs before the next one runs. All of it is one step.
- **Time.** A domain with a `:clock` attribute has the action
  `:time/passes`. Verdict draws it with `{:by n}`, `n` one of the run's
  `:steps`, and moves the clock entity's attribute forward; a
  `[:passes ?e attr]` consequence fires for each entity whose `attr` the
  clock passed.
- **Obligations.** One is held for each binding of `:whenever`. It is
  discharged when its actor takes one of the actions it `:owes`, with
  every input it names (a set named is discharged by any set holding it),
  dropped when it stops holding any other way, and blocked while none of
  them is admitted.
- **Multiplicity.** `:lexicon/card` and `:lexicon/inverse` stand for
  invariants: `<attr>.at-least-one`, `.at-most-one`,
  `.inverse-at-least-one`, `.inverse-at-most-one`, counted among the
  holders `:lexicon/while` admits. The system's own name for each is the
  attribute's `:verdict/system` property, `{:inverse-at-most-one name}`.
- **Derived attributes.** One named by a query (`:lexicon/derived q`) is
  recomputed after each step as `(q ?self ?v)`.

## Holding a system to them

```clojure
(def spec
  {:domain  shop                                   ; a lexicon.core/domain
   :adapter adapter
   :time    {:id "clock" :steps [10 40]}           ; the clock entity, and how far time passes
   :weights {:line/add 4 :order/cancel 1}          ; optional
   :compare {:ignore #{} :opaque {}}})             ; optional

(verdict.check/run spec {:cases 200 :seed 1})
;; {:cases 200 :steps .. :admitted .. :failure-count 0 :failures [] :stats {..}}
```

The adapter joins the declarations to the system:

| key | |
|---|---|
| `:init` | `(fn [] state)` |
| `:step` | `(fn [state command] {:state :admitted? :refusal {:reason kw} :events})` |
| `:project` | `(fn [state] world)`: the state in the vocabulary's words |
| `:enact` | `(fn [action input state] command)`, the action as `describe-domain` gives it |
| `:consistent?` | optional; `(fn [state events] bool)`, e.g. the state is the fold of its events |
| `:violations` | optional; `(fn [state] #{name})`, the system's own invariant check |

Every step drawn runs on the system and, from the system's own projected
world, on the model; the run always continues from the system's state.
A step fails when:

| check | |
|---|---|
| `:agreement` | the system admits it exactly when the model does not |
| `:wrong-reason` | both refused, every check before the model's first failing one is decided, and the system's reason is another |
| `:ambiguous-guard` | the action's `:where` bound more than once |
| `:world-diff` | the predicted world is not the system's, attribute by attribute, up to renaming of created ids |
| `:model` | the model's execution broke the declarations: a move off an edge, a created entity not in an initial state |
| `:invariant` | an invariant, declared or from multiplicity, newly finds a violation |
| `:system-violation` | the system names a violation of its own the model does not know |
| `:system-disagrees` | the system names a violation where the model's invariants find none |
| `:inconsistent` | the system's state is no longer the fold of its events |

Each failure is reported at the step that brings it about, never at the
steps after it. A run shrinks each distinct failure (`signature`) once, by
deleting steps while the first failing step still fails the same way; a
shorter trace in which an actor breaks a promise is no trace at all.

**Generation.** A step is drawn from the world as it stands. An input is
drawn param by param from its domain (`[:ref kind]`, `[:maybe-ref kind]`,
`[:mint kind]`, `[:refs kind {:max n}]`, `[:pairs kind]`, `[:one-of
attr]`, `[:schema s]`), searching the references for a combination the
action admits; `:refuse-pct` of steps look for a refused one instead, for a
reason picked uniformly among those found. `:owed-pct` of steps are drawn
from what is owed. An action is otherwise picked in proportion to its
weight. An actor's promise is always honoured.

**Rare paths.** A run keeps the keys its steps have reached, carried from
case to case and returned as `:seen`. A key is read off a step's admission
(admitted, refused for a reason, taken in a named outcome, a set param of
none, one or several), its execution (an edge taken, a consequence fired)
and the world it left (per lifecycle state and the to-one references its
entities hold, one entity or several in it; which non-terminal states stand
together; a reference to many holding one or several). `:explore-pct` of
steps first look for a step reaching a key not seen yet: the actions with an
admission key not yet seen are admitted first, their sets grown as a drawn
input's are; failing that, `:explore-executes` admitted inputs are executed
on the model, the actions that could take an unseen edge or fire an unseen
consequence first, and the one reaching the most unseen keys is taken (a
state several entities stand in weighs most). The keys are finite, so once a
run has reached what it can, a look costs only itself. With `:owed-spread`
(the default), each case draws its own `:owed-pct`, from 0 to twice the one
given, so some cases let what is owed pile up. A path needing several rare
steps in a row that other actions undo can still go unreached; a scenario
covers it, and weights make it likelier.

**Counters.** A run's `:stats` count, per action, drawn, admitted, refused
and the system's reasons; per named outcome, taken; per requirement,
checked, refused, the sole cause, and refusals the system gave its reason
for; per consequence, triggered, fired (its bindings: one triggered and
never fired is vacuous) and steps it fired in whose world the system
agreed; per lifecycle edge, taken, and by what; per obligation, owed,
discharged, dropped, blocked, drawn and outstanding; per promise, held and
broken. `coverage` says what a run never reached.

`run-case` returns where a case ended (`:state`, `:world`) and the keys it
reached (`:seen`). A run given
`:observe {:init v :step f}` folds every step of each case, its
`check-step` result with its `:action` and `:input`, into that case's
`:observed`, returned in case order.

**Scenarios.** `scenarios` runs each scenario of the domain on the system
and the model together: every step admitted or refused as it says, with
every check passing, and each clause set of `:then` finding something in
the final world.

**Problems.** `verdict.model/problems` reads, without running anything,
what the declarations get wrong: a word a condition names that does not
exist; a query undefined, recursive or given the wrong number of
arguments; a lifecycle edge no action or consequence takes; a state that
is not terminal and has no edge out; a requirement nothing requires; an
obligation its actor cannot discharge; a multiplicity that is ill-formed
or says nothing; a consequence waiting for a state never entered, or for
time with no clock; consequences on one trigger with no order between
them. `spec` refuses to run declarations with any.

## Pages

`verdict.render` writes markdown read off the declarations and a run:
`entity-page` (what is known, its life and who moves it, what it requires,
what can be done to it and what follows, what is owed, what holds),
`actor-page` (what it sees, may do, owes and promises), `run-page` (every
counter and what was never reached) and `scenario-page`. Each declaration
is introduced by its `:doc`, its condition after it as code.

## Namespaces

| namespace | |
|---|---|
| `verdict.query` | the Datalog subset: `q`, `query`, `holds?`, `compile-rules`, `attributes`, `rule-problems` |
| `verdict.model` | the domain executed: `index`, `admission`, `execute`, `owed`, `obligations-held`, `violations`, `world-diff`, `problems`, `edge-report` |
| `verdict.generate` | steps drawn from a world: `engine`, `draw-step`, `candidates`, `fill-missing`, `mint` |
| `verdict.check` | the harness: `spec`, `check-step`, `run-case`, `run`, `replay`, `shrink`, `signature`, `scenarios`, `coverage` |
| `verdict.render` | the pages |
| `verdict.test-check` | `property`, `failure` |

## Tests

From `verdict/`: `clojure -M:test`, `clojure -M:malli-new:test` and
`bb test`. They run over a toy shop (`verdict.toy`) declared with Lexicon,
with a planted defect per check, each shown caught and shrunk to its
smallest trace.
