(ns verdict.render-test
  "The pages read off the toy shop's declarations and a run of it."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [verdict.check :as check]
   [verdict.render :as render]
   [verdict.toy :as toy]))

(def s (check/spec (toy/spec)))
(def result (check/run s {:cases 10 :seed 1}))

(defn- has? [page & xs] (every? #(str/includes? page %) xs))

(deftest an-entity-page
  (let [page (render/entity-page s :order result)]
    (is (has? page "# Order" "## Its life" "open → placed" "## What it requires" "It is open."
              "#### order/cancel" "it was placed: its refund is owed" "then, in the same step:"
              "Cancelling an order voids every live line of it." "## What is owed because of it"
              "The warehouse owes every packed order its shipping." "| obligation | owed |"
              "The system calls a breach `:placed-without-lines`."))
    (testing "the parcel's page shows its multiplicity"
      (is (has? (render/entity-page s :parcel) "→ order (several)" "1..n; each held by 0..1")))))

(deftest an-actor-page
  (let [page (render/actor-page s :carrier result)]
    (is (has? page "# Carrier" "## What it sees" "`:order/status`" "#### order/delivered"
              "## What it owes" "## What it promises" "| `:order/delivered` |"))))

(deftest a-run-page
  (let [page (render/run-page s result)]
    (is (has? page "No check failed." "## Actions" "## Consequences" "## Obligations" "## Lifecycle edges" "## Never reached")))
  (let [r (check/run (toy/spec #{:bump-twice}) {:cases 10 :seed 1})
        page (render/run-page (toy/spec #{:bump-twice}) r)]
    (is (has? page "distinct failure(s)" ":world-diff" "1. order/open"))))

(deftest a-scenario-page
  (is (has? (render/scenario-page s) "an order is placed, packed, shipped and delivered — held" "refused `:empty`"))
  (is (has? (render/scenario-page (toy/spec #{:ignores-deadlines})) "**did not hold**")))
