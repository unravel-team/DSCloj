(ns dscloj.parse-output-lenient-test
  "parse-output on the messy replies real models send: JSON without field
  markers, slightly broken or chatty JSON, values on the marker line,
  loose booleans, quoted enum values, whole-number floats, and leading
  <think> blocks."
  (:require [clojure.test :refer [deftest is testing]]
            [dscloj.core :as dscloj]))

(def ^:private two-fields
  {:outputs [{:name :answer :spec :string}
             {:name :count :spec :int}]})

(def ^:private items-module
  {:outputs [{:name :items :spec [:vector [:map [:x :int]]]}]})

(def ^:private map-module
  {:outputs [{:name :metadata :spec [:map [:title :string]]}]})

;; =============================================================================
;; 1. JSON anywhere in the reply
;; =============================================================================

(deftest json-object-of-fields-test
  (testing "a reply that is one JSON object keyed by the output fields"
    (is (= {:answer "Paris" :count 3}
           (dscloj/parse-output "{\"answer\": \"Paris\", \"count\": 3}"
                                two-fields))))

  (testing "the object can be fenced and surrounded by prose"
    (is (= {:answer "Paris" :count 3}
           (dscloj/parse-output
            (str "Sure, here it is:\n```json\n"
                 "{\"answer\": \"Paris\", \"count\": 3}\n```\nThanks!")
            two-fields))))

  (testing "snake_case keys match kebab-case field names"
    (let [module {:outputs [{:name :action-items :spec [:vector :string]}
                            {:name :n :spec :int}]}]
      (is (= {:action-items ["a"] :n 1}
             (dscloj/parse-output "{\"action_items\": [\"a\"], \"n\": 1}"
                                  module)))))

  (testing "a field missing from the object is nil"
    (is (= {:answer "Paris" :count nil}
           (dscloj/parse-output "{\"answer\": \"Paris\"}" two-fields))))

  (testing "single output: an object keyed by the field is unwrapped"
    (is (= {:metadata {:title "Sync"}}
           (dscloj/parse-output "{\"metadata\": {\"title\": \"Sync\"}}"
                                map-module))))

  (testing "single output: a bare object is the value itself"
    (is (= {:metadata {:title "Sync"}}
           (dscloj/parse-output "{\"title\": \"Sync\"}" map-module))))

  (testing "an object whose keys are not output fields is not used"
    (is (= {:answer nil :count nil}
           (dscloj/parse-output "{\"foo\": 1}" two-fields))))

  (testing "markers win over a JSON object elsewhere in the reply"
    (is (= {:answer "Rome" :count 2}
           (dscloj/parse-output
            (str "{\"answer\": \"Paris\", \"count\": 3}\n"
                 "[[ ## answer ## ]]\nRome\n[[ ## count ## ]]\n2")
            two-fields)))))

(deftest json-repair-test
  (testing "trailing commas in objects and arrays are dropped"
    (is (= [{:x 1} {:x 2}]
           (:items (dscloj/parse-output
                    "[[ ## items ## ]]\n[{\"x\": 1,}, {\"x\": 2},]"
                    items-module)))))

  (testing "commas inside strings are left alone"
    (is (= {:title "a,}"}
           (:metadata (dscloj/parse-output
                       "[[ ## metadata ## ]]\n{\"title\": \"a,}\",}"
                       map-module)))))

  (testing "JSON is pulled out of surrounding prose"
    (is (= {:title "Sync"}
           (:metadata (dscloj/parse-output
                       (str "[[ ## metadata ## ]]\n"
                            "Here you go: {\"title\": \"Sync\"} hope it helps")
                       map-module))))
    (is (= [{:x 1}]
           (:items (dscloj/parse-output
                    "[[ ## items ## ]]\nThe items are [{\"x\": 1}]."
                    items-module)))))

  (testing "brackets inside JSON strings do not end the value early"
    (is (= {:title "a } b ] c"}
           (:metadata (dscloj/parse-output
                       "[[ ## metadata ## ]]\nok {\"title\": \"a } b ] c\"} done"
                       map-module)))))

  (testing "unrecoverable JSON still falls back to the raw string"
    (is (= "no json here"
           (:items (dscloj/parse-output "[[ ## items ## ]]\nno json here"
                                        items-module))))))

;; =============================================================================
;; 2. Value on the marker line
;; =============================================================================

(deftest value-on-marker-line-test
  (testing "values written on the same line as their markers"
    (is (= {:answer "Paris" :count 3}
           (dscloj/parse-output "[[ ## answer ## ]] Paris\n[[ ## count ## ]] 3"
                                two-fields))))

  (testing "an empty field before the next marker stays empty"
    (is (= {:answer "" :count 3}
           (dscloj/parse-output "[[ ## answer ## ]]\n[[ ## count ## ]]\n3"
                                two-fields))))

  (testing "multiline values still end at the next marker"
    (is (= {:answer "line 1\nline 2" :count 3}
           (dscloj/parse-output
            "[[ ## answer ## ]]\nline 1\nline 2\n\n[[ ## count ## ]]\n3"
            two-fields)))))

;; =============================================================================
;; 3. Booleans
;; =============================================================================

(deftest boolean-parsing-test
  (let [module {:outputs [{:name :ok :spec :boolean}]}
        parse #(:ok (dscloj/parse-output (str "[[ ## ok ## ]]\n" %) module))]
    (testing "true spellings"
      (doseq [v ["True" "true" "TRUE" "yes" "Yes" "1" "true."]]
        (is (true? (parse v)) v)))
    (testing "false spellings"
      (doseq [v ["False" "false" "no" "NO" "0"]]
        (is (false? (parse v)) v)))
    (testing "anything else stays a string so validation rejects it"
      (doseq [v ["maybe" "it depends"]]
        (is (= v (parse v)) v)
        (is (thrown? clojure.lang.ExceptionInfo
                     (dscloj/validate-outputs (:outputs module)
                                              {:ok (parse v)})))))))

;; =============================================================================
;; 4. Quoted enum values and whole-number floats
;; =============================================================================

(deftest enum-quote-test
  (let [module {:outputs [{:name :status :spec [:enum "proposed" "confirmed"]}]}
        parse #(:status (dscloj/parse-output (str "[[ ## status ## ]]\n" %)
                                             module))]
    (testing "quotes around an allowed value are removed"
      (is (= "confirmed" (parse "\"confirmed\"")))
      (is (= "confirmed" (parse "'confirmed'"))))
    (testing "unquoted values are unchanged"
      (is (= "confirmed" (parse "confirmed"))))
    (testing "quotes are kept when the unquoted value is not allowed"
      (is (= "\"other\"" (parse "\"other\"")))))

  (testing "quotes on plain string fields are kept"
    (let [module {:outputs [{:name :quote :spec :string}]}]
      (is (= "\"hi\"" (:quote (dscloj/parse-output "[[ ## quote ## ]]\n\"hi\""
                                                   module))))))

  (testing "[:maybe [:enum ...]] is handled too"
    (let [module {:outputs [{:name :status
                             :spec [:maybe [:enum "proposed" "confirmed"]]}]}]
      (is (= "proposed"
             (:status (dscloj/parse-output "[[ ## status ## ]]\n\"proposed\""
                                           module)))))))

(deftest whole-number-float-test
  (let [module {:outputs [{:name :n :spec :int}]}
        parse #(:n (dscloj/parse-output (str "[[ ## n ## ]]\n" %) module))]
    (testing "whole-number floats become ints"
      (is (= 3 (parse "3.0")))
      (is (= 3 (parse "3.")))
      (is (= 30 (parse "3e1"))))
    (testing "fractional values stay strings so validation rejects them"
      (is (= "3.5" (parse "3.5"))))
    (testing "JSON numbers in a fields object are coerced the same way"
      (is (= {:answer "x" :count 3}
             (dscloj/parse-output "{\"answer\": \"x\", \"count\": 3.0}"
                                  two-fields))))))

;; =============================================================================
;; 6. Leading <think> blocks
;; =============================================================================

(deftest think-block-test
  (testing "a marker inside a leading <think> block is ignored"
    (is (= {:answer "Rome" :count 2}
           (dscloj/parse-output
            (str "<think>\nmaybe [[ ## answer ## ]]\nParis\n</think>\n"
                 "[[ ## answer ## ]]\nRome\n[[ ## count ## ]]\n2")
            two-fields))))

  (testing "<thinking> blocks are stripped too"
    (is (= {:metadata {:title "Sync"}}
           (dscloj/parse-output
            "<thinking>{\"title\": \"draft\"}</thinking>\n{\"title\": \"Sync\"}"
            map-module))))

  (testing "a <think> tag later in the reply is part of the value"
    (let [module {:outputs [{:name :answer :spec :string}]}]
      (is (= "use <think> tags"
             (:answer (dscloj/parse-output
                       "[[ ## answer ## ]]\nuse <think> tags"
                       module)))))))
