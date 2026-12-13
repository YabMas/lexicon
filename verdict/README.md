# Verdict

Verdict evaluates what Lexicon declares. Lexicon says what a domain's
words are; verdict says what may be done with them and checks that a
system does it. It gives a condition its meaning, adds two declarations,
**operations** and **invariants**, and holds a system to them with
generated operations.

It is kept in Lexicon's repository while it is an experiment, as a module
of its own (DECISIONS.md, 2026-12-13). Lexicon never requires it. Like
Lexicon it runs on JVM Clojure and on babashka, against Malli 0.16.4 and
newer.

## Principles

1. **Declarations are data, read from source.** An operation and an
   invariant are literal maps over the vocabulary's words, as a view is.
2. **Inputs are value shapes.** An operation's input is a Lexicon value
   shape. A reference in it names an entity in the world, and one marked
   `{:verdict/mint true}` names an entity the operation creates. So an
   input is drawn without code written for that operation.
3. **What the system decides is separate from what the actor promises.**
   The system admits an operation exactly when `requires` holds. `assumes`
   is the actor's promise and the system never checks it: a report of an
   outside fact is only ever sent when it is true. Verdict always honours
   `assumes` and holds the system to `requires` in both directions.
4. **The engine is a choice.** Randomness comes from an engine of two
   functions. Shrinking is verdict's own and works on operations: it
   deletes steps and simplifies inputs, and it keeps references by id, so
   no engine's encoding is shrunk.

## Conditions

```
true | false
[:and c ..] [:or c ..] [:not c]
[:= k x] [:< k x] [:<= k x] [:> k x] [:>= k x] [:in k xs]
[:some k c]          something k reaches meets c
[:at-most n k c]     at most n of what k reaches meet c
[:each-before k c]   everything k reached before meets c now

x = literal | [:param p] | [:path k ..] | [:before k] | [:+ x y]
```

`k` reaches through a reference, a relation, or an attribute embedding a
value shape. The meaning is two-valued: a literal nil is a value, and a
computed nil (a parameter bound to nil, a path that reaches nothing)
equals nothing.

`[:before k]` and `:each-before` read what the focus was before. An entity
is found before by its id; a value shape only when it is reached through a
single embedding from something that is, so the embedded value before is
read through the same key. A value shape known from nowhere else, such as
an operation's input, has no before. `verdict.condition/problems` checks a condition against
the vocabulary, and `holds?` evaluates one over a WORLD,
`{entity {id value}}`.

## Declaring

```clojure
(def Ship [:map {:lexicon/value true} [:ship/order {:lexicon/ref :order} :int]])

(def operations
  [{:operation/name :order/ship
    :operation/by :warehouse
    :operation/input :ship
    :operation/on :ship/order
    :operation/requires [:some :ship/order [:= :order/status :placed]]
    :operation/ensures [:some :ship/order
                        [:and [:= :order/status :shipped]
                         [:= :order/shipped-to [:path :order/address :address/city]]]]
    :operation/enacts :ship}])

(def invariants
  [{:invariant/name :order/at-most-three-lines
    :invariant/on :order
    :invariant/holds [:at-most 3 :order/lines true]
    :invariant/system :too-many-lines}])
```

The input vocabulary `:uses` the domain's vocabulary.
`(verdict.operation/problems vocab operations invariants)` lists what is
wrong with the declarations, as data. `:operation/enacts`, and any key
verdict does not name, belongs to the caller.

## Holding a system to them

An adapter joins the declarations to the system:

| key | |
|---|---|
| `:init` | `(fn [] state)` |
| `:step` | `(fn [state command] {:state :admitted? :refusal :events})` |
| `:project` | `(fn [state] world)`: the state in the vocabulary's words |
| `:enact` | `(fn [operation input state] command)` |
| `:consistent?` | optional; `(fn [state events] bool)`, e.g. the state is the fold of its events |
| `:violations` | optional; `(fn [state] #{name})`, the system's own invariant check, compared through `:invariant/system` |

```clojure
(verdict.check/run {:vocab vocab :operations operations :invariants invariants :adapter adapter}
                   {:cases 200 :seed 1})
;; {:cases 200
;;  :failures [{:failure {:kind :agreement :op :order/ship :dir :admitted-without-requires}
;;              :trace [..] :shrunk [{:op :order/open :input {..}} {:op :order/ship :input {..}}]}]
;;  :coverage {..}}
```

Each step is checked four ways:
- **agreement:** the system admits the operation exactly when `requires`
  holds;
- **effect:** `ensures` holds after the operation;
- **invariants:** every invariant holds, and agrees with the system's own
  check;
- **consistency.**

A spec may carry `:weights`, `{operation-name positive-int}`: a run looks
at a weighted operation that many times as often as one left out
(weight 1). Weights are checked against the operations.

A case returned by `run-case` says where it ended, as `:state` and
`:world`. A run given `:observe {:init v :step f}` folds every step of each
case, the `step` result with its `:op` and `:input`, into the case's
`:observed`, and returns them in case order: what a run reached is read in
the same pass, with no replay.

A world the harness projects is `indexed`: a relation's members, and an
entity's ids, are grouped once per world, and every later reading of that
world uses them. A plain map reads the same, by scanning.

`verdict.coverage/missing` says what a run never reached: an operation
never admitted, or never refused; an invariant never checked; a value of an
enumeration never seen. `verdict.test-check/property` runs a spec as a
test.check property, so it fits in a `defspec`.

## Namespaces

| namespace | |
|---|---|
| `verdict.condition` | the condition language: `holds?`, `problems`, `normalize`; a world's index: `indexed`, `members`, `ids` |
| `verdict.operation` | operations and invariants: `problems`, `check!`, `entries`, `by-name`, `weight-problems` |
| `verdict.generate` | inputs and steps drawn from a world: `engine`, `draw-input`, `draw-step`, `mint` |
| `verdict.check` | the harness: `spec`, `step`, `run-case`, `run`, `replay`, `shrink` |
| `verdict.coverage` | what a run reached: `missing` |
| `verdict.test-check` | `property`, `failure` |

## Tests

From `verdict/`: `clojure -M:test`, `clojure -M:malli-new:test` and
`bb test`. They run over a toy shop (`verdict.toy`) with planted defects,
and each check is shown catching its defect, shrunk to the smallest trace.
