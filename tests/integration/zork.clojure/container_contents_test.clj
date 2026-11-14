(ns container-contents-test
  "Room descriptions show what is inside open containers and on surfaces (#46).
  ZIL: DESCRIBE-OBJECTS → PRINT-CONT / DESCRIBE-OBJECT / FIRSTER (gverbs.zil:1681-1840).

  Each expected string is the original r88/840726 output for the same commands
  (dfrotz, 2026-11-14), with the room name and room description left out."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [clojure.string :as str]
            [zork1.actions :as z]
            [gparser :as p]
            [gmain :as g]))

(defn reset-world! []
  (z/load-world!)
  (reset! g/last-cmd nil))

(defn do! [& inputs]
  (doseq [input inputs]
    (with-out-str (g/perform (p/parse input)))))

(defn output-of [thunk]
  (let [sw (java.io.StringWriter.)]
    (binding [*out* sw] (thunk))
    (str/trim (str sw))))

(defn objects-at [room & setup]
  (reset! z/here room)
  (z/update-lit!)
  (apply do! setup)
  (output-of z/describe-objects))

(use-fixtures :each (fn [f] (reset-world!) (f)))

(def bottle-block
  "A bottle is sitting on the table.\nThe glass bottle contains:\n  A quantity of water")

;;; ---------------------------------------------------------------------------
;;; Kitchen: the brown sack and glass bottle on the kitchen table
;;; ---------------------------------------------------------------------------

(deftest kitchen-shows-items-on-table
  (is (= (str "On the table is an elongated brown sack, smelling of hot peppers.\n"
              bottle-block)
         (objects-at :kitchen))))

(deftest kitchen-look-shows-items-on-table
  ;; Whole LOOK, as typed: room name, M-LOOK text, then the table's contents.
  (swap! z/world update-in [:objects :kitchen-window :flags] conj :openbit)
  (reset! z/here :kitchen)
  (z/update-lit!)
  (is (= (str "Kitchen\n"
              "You are in the kitchen of the white house. A table seems to have been used "
              "recently for the preparation of food. A passage leads to the west and a dark "
              "staircase can be seen leading upward. A dark chimney leads down and to the east "
              "is a small window which is open.\n"
              "On the table is an elongated brown sack, smelling of hot peppers.\n"
              bottle-block)
         (output-of #(g/perform (p/parse "look"))))))

(deftest dropped-open-sack-lists-its-contents
  ;; The dropped sack is the kitchen's first child (MOVE puts it in front).
  (is (= (str "There is a brown sack here.\n"
              "The brown sack contains:\n"
              "  A lunch\n"
              "  A clove of garlic\n"
              bottle-block)
         (objects-at :kitchen "take sack" "open sack" "drop sack"))))

(deftest closed-sack-hides-its-contents
  (is (= (str "There is a brown sack here.\n" bottle-block)
         (objects-at :kitchen "take sack" "drop sack"))))

(deftest touched-sack-on-table-with-untouched-bottle-has-no-header
  ;; The original's quirk: printing the bottle's contents during PRINT-CONT's
  ;; FDESC pass clears 1ST?, so FIRSTER's "Sitting on ..." header is skipped and
  ;; the sack is described at level 0.
  (is (= (str bottle-block "\nThere is a brown sack here.")
         (objects-at :kitchen "take sack" "put sack on table"))))

;; dfrotz prints "Sitting on the kitchen table is:" with no trailing space,
;; because dumb-frotz trims trailing whitespace from each line. The story
;; file's string (at 0x902b) is " is: ", and so is FIRSTER in gverbs.zil:1832.
(deftest touched-items-on-table-get-surface-header
  (is (= (str "Sitting on the kitchen table is: \n"
              "  A glass bottle\n"
              "  The glass bottle contains:\n"
              "    A quantity of water\n"
              "  A brown sack")
         (objects-at :kitchen "take sack" "put sack on table"
                     "take bottle" "put bottle on table"))))

(deftest nested-open-container-indents-another-level
  (is (= (str "Sitting on the kitchen table is: \n"
              "  A glass bottle\n"
              "  The glass bottle contains:\n"
              "    A quantity of water\n"
              "  A brown sack\n"
              "  The brown sack contains:\n"
              "    A lunch\n"
              "    A clove of garlic")
         (objects-at :kitchen "take sack" "open sack" "put sack on table"
                     "take bottle" "put bottle on table"))))

;;; ---------------------------------------------------------------------------
;;; Up a Tree: the egg seen through the open nest
;;; ---------------------------------------------------------------------------

(deftest up-a-tree-shows-egg-in-nest
  (is (= (str "Beside you on the branch is a small bird's nest.\n"
              "In the bird's nest is a large egg encrusted with precious jewels, apparently "
              "scavenged by a childless songbird. The egg is covered with fine gold inlay, and "
              "ornamented in lapis lazuli and mother-of-pearl. Unlike most eggs, this one is "
              "hinged and closed with a delicate looking clasp. The egg appears extremely fragile.")
         (objects-at :up-a-tree))))

;;; ---------------------------------------------------------------------------
;;; Living Room: the trophy case (transparent) uses FIRSTER's own header
;;; ---------------------------------------------------------------------------

(deftest trophy-case-lists-treasures
  (is (= (str "A battery-powered brass lantern is on the trophy case.\n"
              "Your collection of treasures consists of:\n"
              "  A sword")
         (objects-at :living-room "take sword" "open case" "put sword in case"))))

(deftest lit-lamp-in-case-is-providing-light-and-listed-first
  (is (= (str "Your collection of treasures consists of:\n"
              "  A brass lantern (providing light)\n"
              "  A sword")
         (objects-at :living-room "take sword" "open case" "put sword in case"
                     "light lamp" "take lamp" "put lamp in case"))))

;;; ---------------------------------------------------------------------------
;;; Troll Room: the NDESCBIT axe inside the troll (an open actor) stays hidden
;;; and no "The troll is holding:" header appears.
;;; ---------------------------------------------------------------------------

(deftest ndescbit-axe-held-by-troll-is-not-listed
  (is (= "A nasty-looking troll, brandishing a bloody axe, blocks all passages out of the room."
         (objects-at :troll-room))))
