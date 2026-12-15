(ns verdict.check-test
  "The toy shop held to its declarations: a faithful shop passes, and each
   planted defect is caught by its check and shrunk to its smallest trace."
  (:require
   [clojure.test :refer [deftest is testing]]
   [clojure.test.check :as tc]
   [verdict.check :as check]
   [verdict.generate]
   [verdict.model]
   [verdict.test-check :as vt]
   [verdict.toy :as toy]))

(deftest a-faithful-system-passes
  (let [r (check/run (toy/spec) {:cases 40 :seed 1})]
    (is (= [] (:failures r)))
    (is (< 1000 (:steps r)))
    (testing "and the run reached what the shop declares"
      (let [cov (check/coverage (toy/spec) r)]
        (is (= [] (:edges-never-taken cov)))
        (is (= [] (:cases-never-taken cov)))
        (is (= [] (:consequences-never-fired cov)) "no consequence is vacuous")
        (is (= [] (:obligations-never-discharged cov)))
        (is (= {} (:promises-broken cov)))))))

(def caught
  "Each mutant, the failures it is caught by, and the actions of the trace
   each is shrunk to."
  {:ship-unplaced
   {{:kind :agreement :action :order/ship :dir :system-admitted} [:order/open :order/ship]
    {:kind :invariant :action :order/ship :invariant :order/placed-has-a-live-line} [:order/open :order/ship]}
   :double-pack
   {{:kind :agreement :action :parcel/pack :dir :system-admitted}
    [:order/open :line/add :order/place :parcel/pack :parcel/pack]
    {:kind :invariant :action :parcel/pack :invariant :parcel/orders.inverse-at-most-one}
    [:order/open :line/add :order/place :parcel/pack :parcel/pack]}
   :place-checks-lines-first
   {{:kind :wrong-reason :action :order/place :system :empty :model :not-open} [:order/place]}
   :bump-twice
   {{:kind :world-diff :action :line/bump :attrs #{[:line :line/quantity]}} [:order/open :line/add :line/bump]}
   :cancel-keeps-lines
   {{:kind :world-diff :action :order/cancel :attrs #{[:line :line/status]}} [:order/open :line/add :order/cancel]
    {:kind :world-diff :action :time/passes :attrs #{[:line :line/status]}} [:order/open :line/add :order/place :time/passes]}
   :ignores-deadlines
   {{:kind :world-diff :action :time/passes :attrs #{[:order :order/status] [:order :order/refund] [:line :line/status]}}
    [:order/open :line/add :order/place :time/passes]
    {:kind :world-diff :action :time/passes
     :attrs #{[:order :order/status] [:order :order/refund] [:line :line/status] [:parcel :exists]}}
    [:order/open :line/add :order/place :parcel/pack :time/passes]}
   :ship-voids-lines
   {{:kind :world-diff :action :order/ship :attrs #{[:line :line/status]}}
    [:order/open :line/add :order/place :parcel/pack :order/ship]
    {:kind :invariant :action :order/ship :invariant :order/placed-has-a-live-line}
    [:order/open :line/add :order/place :parcel/pack :order/ship]}
   :place-empty
   {{:kind :invariant :action :order/place :invariant :order/placed-has-a-live-line} [:order/open :order/place]}
   :declared-open-as-placed
   {{:kind :model :action :order/open :problems #{:not-initial}} [:order/open]
    {:kind :world-diff :action :order/open :attrs #{[:order :order/status]}} [:order/open]}
   :system-misreads
   {{:kind :system-disagrees :action :line/add :system [:too-many-lines]} [:order/open :line/add :line/add :line/add]}
   :cries-wolf
   {{:kind :system-violation :action :order/cancel :system :cancelled-order-seen} [:order/open :order/cancel]
    {:kind :system-violation :action :time/passes :system :cancelled-order-seen}
    [:order/open :line/add :order/place :time/passes]}
   :sloppy-state
   {{:kind :inconsistent :action :order/cancel} [:order/open :order/cancel]}})

(deftest every-check-catches-its-defect
  ;; with the default options: a rare path (a double packing needs an order packed and still
  ;; placed when a packing of it is drawn) is reached by the draws looking for what is unseen
  (doseq [[mutant expected] caught]
    (testing (str mutant)
      (let [{:keys [failures]} (check/run (toy/spec #{mutant}) {:cases 40 :seed 1})]
        (is (= expected (into {} (for [f failures] [(check/signature (:failure f)) (mapv :action (:shrunk f))])))
            "caught by these checks, each shrunk to its smallest trace")))))

(deftest novelty-reaches-the-rare-path
  ;; the double packing is caught with the default options because a step that reaches what the
  ;; run has not (an order packed while another packing of it is drawn) is looked for; drawn
  ;; without that look, the same cases never reach it
  (let [run (fn [o] (check/run (toy/spec #{:double-pack}) (merge {:cases 40 :seed 1} o)))
        with (run {})
        without (run {:explore-pct 0})]
    (is (seq (:failures with)))
    (is (empty? (:failures without)))
    (testing "the run returns the keys it reached, and reaching more is what the look buys"
      (is (set? (:seen with)))
      (is (contains? (:seen with) [:admitted :parcel/pack]))
      (is (< (count (:seen without)) (count (:seen with)))))))

(deftest a-look-for-the-unseen-finds-a-step-that-reaches-it
  (let [s (check/spec (toy/spec))
        ix (check/index-of s)
        {:keys [world seen]} (check/run-case s (verdict.generate/engine 4) {:length 6})
        engine (verdict.generate/engine 9)
        st (verdict.generate/explore engine ix world (:action-order ix) seen verdict.generate/defaults)]
    (is (some? st))
    (let [adm (verdict.model/admission ix world (:action st) (:input st))
          exec (when (:admitted? adm) (verdict.model/execute ix world (:action st) (:input st)))]
      (is (some #(not (contains? seen %))
                (verdict.generate/step-keys ix st adm exec (:world exec)))
          "what it found reaches a key the case had not"))
    (testing "with everything already seen, there is nothing to look for"
      (is (nil? (verdict.generate/explore engine ix world (:action-order ix)
                                          (reify clojure.lang.IFn (invoke [_ _] true))
                                          verdict.generate/defaults))))))

(deftest each-case-draws-its-own-share-of-what-is-owed
  (let [shares (set (for [i (range 60)]
                      (:owed-pct (verdict.generate/case-profile {:owed-pct 50 :owed-spread true} (verdict.generate/engine i)))))]
    (is (every? #(<= 0 % 100) shares))
    (is (some #(< % 10) shares) "a case that seldom discharges, so what is owed piles up")
    (is (some #(> % 90) shares) "and one that discharges at once"))
  (is (= 50 (:owed-pct (verdict.generate/case-profile {:owed-pct 50 :owed-spread false} (verdict.generate/engine 1))))))

(deftest a-shrunk-trace-replays-as-data
  (let [{:keys [failures]} (check/run (toy/spec #{:bump-twice}) {:cases 20 :seed 1})
        trace (:shrunk (first failures))]
    (is (= [:order/open :line/add :line/bump] (mapv :action trace)))
    (is (= {:kind :world-diff :action :line/bump :attrs #{[:line :line/quantity]}}
           (check/signature (:failure (check/replay (toy/spec #{:bump-twice}) trace)))))
    (is (contains? (check/replay (toy/spec) trace) :world) "the faithful shop takes it")))

(deftest an-actor-s-promise-is-never-broken
  (let [s (check/spec (toy/spec))
        trace [{:action :order/open :input {:o 1 :city "Lyon"}}
               {:action :order/delivered :input {:o 1}}]]
    (testing "a carrier reporting an order that was never shipped is no trace at all"
      (is (= {:invalid (second trace)} (check/replay s trace))))
    (testing "generation never draws one, and the run counts the promise kept"
      (let [r (check/run s {:cases 20 :seed 2})]
        (is (pos? (get-in r [:stats :promises :order/delivered :held] 0)))
        (is (zero? (get-in r [:stats :promises :order/delivered :broken] 0)))))))

(deftest what-is-owed-is-drawn-and-counted
  (let [r (check/run (toy/spec) {:cases 20 :seed 3})
        o (get-in r [:stats :obligations :order/owes-shipping])]
    (is (pos? (:owed o)))
    (is (pos? (:discharged o)))
    (is (pos? (:drawn o)))
    (is (= (:drawn o) (:drawn-admitted o)) "an owed step is drawn only when it is admitted")
    (testing "a packing discharges what it owes by holding the order in its set"
      (is (pos? (get-in r [:stats :obligations :order/owes-packing :discharged] 0))))
    (testing "with nothing drawn from what is owed, less of it is discharged"
      (let [r0 (check/run (toy/spec) {:cases 20 :seed 3 :owed-pct 0})]
        (is (< (get-in r0 [:stats :obligations :order/owes-shipping :discharged] 0) (:discharged o)))))))

(deftest a-case-says-where-it-ended
  (let [s (check/spec (toy/spec))
        {:keys [state world trace]} (check/run-case s (verdict.generate/engine 6) {:length 12})]
    (is (= 12 (count trace)))
    (is (= world ((get-in s [:adapter :project]) state)))
    (is (= {:world world} (select-keys (check/replay s trace) [:world])) "the end a replay reaches"))
  (testing "and a run folds every step of each case"
    (let [r (check/run (toy/spec) {:cases 3 :length 10 :seed 6
                                   :observe {:init 0 :step (fn [n {:keys [admitted?]}] (cond-> n admitted? inc))}})]
      (is (= 3 (count (:observed r))))
      (is (= (:admitted r) (reduce + (:observed r)))))))

(deftest a-weight-shifts-what-a-run-looks-at
  (let [drawn (fn [w] (get-in (check/run (assoc (toy/spec) :weights w) {:cases 10 :seed 4})
                              [:stats :actions :order/cancel :drawn]))]
    (is (< (drawn {:order/cancel 1}) (drawn {:order/cancel 12})))))

(deftest scenarios-run-on-the-system
  (is (= [true true] (mapv :ok? (check/scenarios (toy/spec)))))
  (testing "a shop that ignores its deadlines fails the scenario about one"
    (let [[_ late] (check/scenarios (toy/spec #{:ignores-deadlines}))]
      (is (not (:ok? late)))
      (is (= [:world-diff] (map :kind (:failures (nth (:steps late) 4)))))
      (is (= [false false false false] (mapv :holds? (:then late)))))))

(deftest a-broken-declaration-is-refused
  (testing "a problem the declarations hold stops the run before it starts"
    (is (= [{:problem :requirement-unused :requirement 'order/paid}]
           (:problems (try (check/spec (assoc (toy/spec) :domain
                                              (toy/domain-with #(update-in % [:behaviour 0 :lexicon/requirements] conj
                                                                           '{:name order/paid :doc "It is paid." :params [?o]
                                                                             :refusal :unpaid :holds [[?o :order/refund :owed]]}))))
                           (catch Exception e (ex-data e)))))))
  (testing "and so does a weight of an action that does not exist"
    (is (= [{:problem :weight-of-no-action :action :order/teleport}]
           (:problems (try (check/spec (assoc (toy/spec) :weights {:order/teleport 2}))
                           (catch Exception e (ex-data e))))))))

(deftest under-test-check
  (is (:pass? (tc/quick-check 20 (vt/property (toy/spec)) :seed 5)))
  (let [r (tc/quick-check 20 (vt/property (toy/spec #{:bump-twice})) :seed 5)]
    (is (not (:pass? r)))
    (is (= {:kind :world-diff :action :line/bump :attrs #{[:line :line/quantity]}}
           (check/signature (:verdict/failure (vt/failure r)))))
    (is (= [:order/open :line/add :line/bump] (mapv :action (:verdict/shrunk (vt/failure r)))))))
