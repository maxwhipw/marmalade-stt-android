# #195 barge-in onset tables

442 trials, 56 speakers; 160 backchannels. Onset rule: Silero v5, 100 ms blocks voiced at >= 0.5, 3 voiced blocks, dropped after > 200 ms unvoiced. Latency: voice start to the end of the trigger block, audio time (x7 adds its 24 ms frame delay and compute on top). Echo: ESR against the owner's voice.

## 1. Owner onset through x7 with the owner's stored print

median / p90 latency ms · never triggered % · something else (echo or talker) started a trigger first %

| echo | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| none | 305 / 675 · 0.0 · 0.0 | 317 / 610 · 0.0 · 53.2 | 311 / 677 · 0.0 · 1.1 | 311 / 655 · 0.0 · 18.1 |
| residual -30 dB | 309 / 633 · 0.0 · 25.8 | 322 / 572 · 0.0 · 64.3 | 311 / 668 · 0.0 · 5.7 | 312 / 623 · 0.0 · 31.9 |
| residual -14 dB | 311 / 554 · 0.0 · 46.2 | 326 / 485 · 0.0 · 82.1 | 317 / 614 · 0.0 · 24.4 | 316 / 534 · 0.0 · 50.9 |
| raw r 0.6 (-5 dB) | 311 / 569 · 0.0 · 46.6 | 324 / 470 · 0.0 · 85.5 | 318 / 548 · 0.0 · 41.4 | 317 / 505 · 0.0 · 57.8 |
| raw r 0.88 (+11 dB) | 329 / 617 · 0.0 · 50.7 | 345 / 510 · 0.0 · 74.2 | 351 / 671 · 0.0 · 57.0 | 343 / 612 · 0.0 · 60.6 |

## 5a. Owner onset on the raw (echo-cancelled) audio, no x7

median / p90 latency ms · never triggered % · something else (echo or talker) started a trigger first %

| echo | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| none | 299 / 668 · 0.0 · 0.0 | 350 / 473 · 0.0 · 100.0 | 323 / 744 · 0.0 · 5.2 | 319 / 610 · 0.0 · 35.1 |
| residual -30 dB | 311 / 465 · 0.0 · 89.1 | 328 / 450 · 0.0 · 100.0 | 326 / 750 · 0.0 · 14.5 | 322 / 499 · 0.0 · 67.9 |
| residual -14 dB | 306 / 464 · 0.0 · 97.5 | 298 / 442 · 0.0 · 100.0 | 332 / 655 · 0.2 · 49.5 | 313 / 478 · 0.1 · 82.4 |
| raw r 0.6 (-5 dB) | 303 / 468 · 0.0 · 98.4 | 286 / 441 · 0.0 · 100.0 | 329 / 486 · 0.0 · 85.1 | 306 / 469 · 0.0 · 94.5 |
| raw r 0.88 (+11 dB) | 309 / 458 · 0.0 · 98.2 | 298 / 455 · 0.0 · 99.8 | 311 / 469 · 0.0 · 97.3 | 306 / 460 · 0.0 · 98.4 |

## 2. Echo alone (reply playing, nobody talking): triggers per minute of reply, x7 · raw

| echo | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| none | 0.00 · 0.00 | 42.24 · 135.42 | 0.41 · 1.28 | 14.22 · 45.57 |
| residual -30 dB | 19.76 · 127.82 | 57.18 · 147.42 | 4.10 · 7.17 | 27.01 · 94.14 |
| residual -14 dB | 38.58 · 136.70 | 104.96 · 172.21 | 23.27 · 53.19 | 55.60 · 120.70 |
| raw r 0.6 (-5 dB) | 38.06 · 137.73 | 118.43 · 175.47 | 44.33 · 119.84 | 66.94 · 144.34 |
| raw r 0.88 (+11 dB) | 48.68 · 138.73 | 96.87 · 154.18 | 59.73 · 138.87 | 68.43 · 143.93 |

Minutes per cell: 37 per condition.

## 3. A stranger alone at +0 dB against the owner's level: share of stranger utterances that trigger within 3.5 s %, median / p90 latency ms when they do; x7 (owner's print) · raw; [the background alone in the same window, x7 · raw %]

| echo | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| none | 92.5 (309 / 740) · 100.0 (299) [0.0 · 0.0] | 100.0 (335 / 610) · 100.0 (350) [43.0 · 100.0] | 91.6 (339 / 858) · 100.0 (323) [1.6 · 2.0] | 94.7 (322 / 745) · 100.0 (319) [14.9 · 34.0] |
| residual -30 dB | 96.2 (311 / 693) · 100.0 (311) [22.9 · 98.6] | 99.8 (332 / 601) · 100.0 (328) [59.7 · 100.0] | 91.4 (337 / 873) · 100.0 (326) [7.0 · 9.0] | 95.8 (322 / 736) · 100.0 (322) [29.9 · 69.2] |
| residual -14 dB | 99.8 (318 / 778) · 100.0 (306) [38.5 · 100.0] | 100.0 (336 / 493) · 100.0 (298) [89.4 · 100.0] | 97.1 (358 / 990) · 99.8 (332) [31.4 · 59.0] | 98.9 (332 / 775) · 99.9 (313) [53.1 · 86.3] |
| raw r 0.6 (-5 dB) | 99.8 (322 / 740) · 100.0 (303) [39.6 · 100.0] | 100.0 (330 / 486) · 100.0 (286) [93.9 · 100.0] | 98.9 (354 / 844) · 100.0 (329) [51.6 · 98.2] | 99.5 (333 / 689) · 100.0 (306) [61.7 · 99.4] |
| raw r 0.88 (+11 dB) | 99.1 (363 / 841) · 100.0 (309) [50.5 · 100.0] | 99.8 (354 / 587) · 100.0 (298) [89.4 · 100.0] | 98.2 (393 / 876) · 100.0 (311) [62.2 · 100.0] | 99.0 (369 / 803) · 100.0 (306) [67.3 · 100.0] |

## 3. A stranger alone at -6 dB against the owner's level: share of stranger utterances that trigger within 3.5 s %, median / p90 latency ms when they do; x7 (owner's print) · raw; [the background alone in the same window, x7 · raw %]

| echo | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| none | 91.2 (305 / 723) · 100.0 (295) [0.0 · 0.0] | 100.0 (349 / 710) · 100.0 (350) [43.0 · 100.0] | 85.7 (416 / 1127) · 98.9 (372) [1.6 · 2.0] | 92.3 (332 / 803) · 99.6 (325) [14.9 · 34.0] |
| residual -30 dB | 97.7 (311 / 709) · 100.0 (310) [22.9 · 98.6] | 99.5 (347 / 644) · 100.0 (330) [59.7 · 100.0] | 85.7 (403 / 1146) · 98.6 (381) [7.0 · 9.0] | 94.3 (337 / 803) · 99.5 (333) [29.9 · 69.2] |
| residual -14 dB | 99.8 (319 / 778) · 100.0 (309) [38.5 · 100.0] | 100.0 (342 / 495) · 100.0 (298) [89.4 · 100.0] | 91.6 (416 / 1223) · 99.1 (378) [31.4 · 59.0] | 97.1 (346 / 840) · 99.7 (321) [53.1 · 86.3] |
| raw r 0.6 (-5 dB) | 99.3 (325 / 741) · 100.0 (304) [39.6 · 100.0] | 100.0 (335 / 492) · 100.0 (286) [93.9 · 100.0] | 96.8 (413 / 1005) · 100.0 (350) [51.6 · 98.2] | 98.7 (349 / 775) · 100.0 (310) [61.7 · 99.4] |
| raw r 0.88 (+11 dB) | 97.7 (436 / 1290) · 100.0 (312) [50.5 · 100.0] | 99.8 (379 / 803) · 100.0 (309) [89.4 · 100.0] | 94.1 (471 / 1583) · 100.0 (329) [62.2 · 100.0] | 97.2 (430 / 1208) · 100.0 (317) [67.3 · 100.0] |

## 4. The owner's backchannels: share that trigger within 1.2 s of their onset %, median latency ms; x7 (owner's print) · raw; [the background alone triggering in a 1.2 s window, from the main trials' streams, x7 · raw %]

160 AMI segments from 16 speakers (YEAH 66, MM-HMM 35, OKAY 29, MM 14, YEP 7, HMM 7, RIGHT 2); voiced span median 0.37 s; level against the speaker's usual speech median -5.8 dB.

| echo | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| none | 93.8 (281) · 96.9 (279) [0.0 · 0.0] | 90.0 (316) · 98.8 (356) [36.9 · 98.4] | 62.5 (306) · 54.4 (304) [0.9 · 1.4] | 82.1 (297) · 83.3 (304) [12.6 · 33.3] |
| residual -30 dB | 93.8 (288) · 93.1 (305) [17.4 · 87.3] | 91.2 (310) · 99.4 (343) [45.7 · 98.9] | 63.7 (306) · 51.9 (305) [4.8 · 6.1] | 82.9 (303) · 81.5 (317) [22.6 · 64.1] |
| residual -14 dB | 93.1 (290) · 96.2 (309) [28.5 · 90.3] | 96.9 (333) · 100.0 (329) [78.3 · 100.0] | 61.3 (314) · 60.6 (320) [19.2 · 39.1] | 83.8 (310) · 85.6 (317) [42.0 · 76.5] |
| raw r 0.6 (-5 dB) | 92.5 (308) · 94.4 (297) [29.9 · 90.7] | 96.9 (333) · 99.4 (298) [86.2 · 100.0] | 68.1 (331) · 86.2 (332) [36.9 · 82.6] | 85.8 (322) · 93.3 (309) [51.0 · 91.1] |
| raw r 0.88 (+11 dB) | 67.5 (332) · 90.6 (333) [38.5 · 91.0] | 83.8 (359) · 93.8 (343) [74.7 · 95.9] | 57.5 (350) · 88.8 (343) [46.6 · 91.2] | 69.6 (343) · 91.0 (341) [53.2 · 92.7] |


## Phase 2 tables: residuals from the Pixel 6a run

442 trials. Residuals against the owner's level. media: -40 dB flat from the start of the stream. call-s1: the reply starts at 1 s (nothing before), its first second adds the echo's band under 500 Hz at -18 dB, then -40 dB flat; the owner starts 0.5 s into the reply. Latency as phase 1 (audio time; x7 adds 24 ms and compute).

## P1. Owner onset, x7 with the owner's print ‖ raw: median / p90 ms · never % · something else started a trigger first %

| arm | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| media path (flat -40 dB) | 308 / 673 · 0.0 · 7.0 ‖ 311 / 475 · 0.0 · 75.1 | 317 / 580 · 0.0 · 56.1 ‖ 342 / 470 · 0.0 · 100.0 | 311 / 677 · 0.0 · 1.8 ‖ 324 / 753 · 0.0 · 8.4 | 311 / 655 · 0.0 · 21.6 ‖ 324 / 517 · 0.0 · 61.2 |
| call path, first reply (s1 < 500 Hz at -18 dB, then -40) | 340 / 509 · 0.0 · 55.9 ‖ 349 / 455 · 0.0 · 76.9 | 322 / 533 · 0.0 · 63.1 ‖ 350 / 472 · 0.0 · 100.0 | 317 / 654 · 0.0 · 10.0 ‖ 334 / 745 · 0.2 · 17.6 | 325 / 555 · 0.0 · 43.0 ‖ 344 / 495 · 0.1 · 64.9 |

## P2. Echo alone, nobody talking: x7 · raw

Triggers per minute of reply (media: the whole stream; call-s1: after the reply's first second), and for call-s1 the share of reply starts with a trigger in the first second, %.

| measure | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| media, per minute | 4.94 · 109.60 | 47.10 · 140.93 | 0.41 · 2.82 | 17.48 · 84.45 |
| call-s1, per minute after s1 | 10.63 · 84.03 | 47.78 · 143.71 | 1.13 · 2.13 | 19.85 · 76.62 |
| call-s1, trigger in s1 % | 60.0 · 84.8 | 58.4 · 100.0 | 9.7 · 17.6 | 42.7 · 67.5 |

## P3. A stranger alone at +0 dB: share that trigger %, median ms when they do; x7 (owner's print) · raw; [the background alone in the same window, x7 · raw %]

| arm | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| media path (flat -40 dB) | 96.2 (309) · 100.0 (311) [7.9 · 89.1] | 99.8 (342) · 100.0 (342) [48.2 · 100.0] | 92.3 (338) · 100.0 (324) [1.1 · 3.6] | 96.1 (322) · 100.0 (324) [19.1 · 64.3] |
| call path, first reply (s1 < 500 Hz at -18 dB, then -40) | 95.5 (340) · 100.0 (349) [46.8 · 97.1] | 100.0 (342) · 100.0 (350) [58.4 · 100.0] | 91.9 (349) · 99.8 (334) [7.7 · 12.9] | 95.8 (343) · 99.9 (344) [37.6 · 70.0] |

## P3. A stranger alone at -6 dB: share that trigger %, median ms when they do; x7 (owner's print) · raw; [the background alone in the same window, x7 · raw %]

| arm | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| media path (flat -40 dB) | 95.5 (310) · 100.0 (311) [7.9 · 89.1] | 99.8 (355) · 100.0 (343) [48.2 · 100.0] | 85.5 (406) · 98.9 (381) [1.1 · 3.6] | 93.6 (334) · 99.6 (337) [19.1 · 64.3] |
| call path, first reply (s1 < 500 Hz at -18 dB, then -40) | 94.8 (340) · 100.0 (347) [46.8 · 97.1] | 100.0 (355) · 100.0 (348) [58.4 · 100.0] | 86.4 (402) · 98.9 (411) [7.7 · 12.9] | 93.7 (355) · 99.6 (357) [37.6 · 70.0] |

## P4. CAM++ on the raw audio (#194's table 1): EER [95 %] (its threshold) · FR / FA at 0.29, %

### media path (flat -40 dB)

| length | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| 0.5 s | 14.3 [11.6–16.5] (0.16) · 38.7 / 1.0 | 21.3 [18.0–23.7] (0.13) · 58.6 / 0.8 | 18.4 [15.6–21.5] (0.13) · 57.0 / 0.8 | 17.9 [15.8–20.5] (0.14) · 51.4 / 0.9 |
| 1 s | 5.4 [3.4–7.4] (0.24) · 7.9 / 2.5 ✓ | 12.2 [9.8–14.4] (0.19) · 23.3 / 1.9 | 9.1 [6.6–10.8] (0.21) · 17.6 / 2.2 | 9.2 [6.8–10.9] (0.21) · 16.3 / 2.2 |
| 1.5 s | 4.1 [2.2–5.6] (0.28) · 4.3 / 3.2 ✓ | 7.2 [5.2–9.8] (0.24) · 11.1 / 2.9 | 6.6 [4.9–8.3] (0.24) · 10.2 / 2.8 | 6.1 [4.5–7.7] (0.25) · 8.5 / 3.0 ✓ |
| 2 s | 2.8 [1.8–4.1] (0.31) · 2.5 / 3.6 ✓ | 6.3 [4.3–9.4] (0.25) · 9.0 / 3.5 ✓ | 5.4 [3.8–6.9] (0.26) · 7.5 / 3.5 ✓ | 5.1 [3.6–6.5] (0.27) · 6.3 / 3.5 ✓ |
| 3 s | 2.5 [1.2–3.9] (0.32) · 2.0 / 4.4 ✓ | 4.3 [2.7–6.3] (0.29) · 4.8 / 4.1 ✓ | 3.8 [2.2–5.6] (0.29) · 3.8 / 4.0 ✓ | 3.8 [2.3–5.1] (0.30) · 3.5 / 4.1 ✓ |
| assistant alone accepted | 0.2 / 0.2 / 0.4 / 0.5 / 0.8 (0.5 s / 1 s / 1.5 s / 2 s / 3 s) | | | |

### call path, first reply (s1 < 500 Hz at -18 dB, then -40)

| length | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| 0.5 s | 14.3 [11.9–16.9] (0.15) · 39.8 / 0.9 | 21.3 [18.4–24.4] (0.12) · 60.2 / 0.7 | 17.9 [15.8–20.7] (0.13) · 57.2 / 0.8 | 18.1 [16.0–20.3] (0.14) · 52.4 / 0.8 |
| 1 s | 5.4 [3.8–7.9] (0.24) · 9.0 / 2.3 ✓ | 12.2 [9.8–14.2] (0.18) · 24.0 / 1.7 | 8.8 [6.8–10.3] (0.21) · 18.6 / 2.2 | 9.0 [6.8–10.6] (0.21) · 17.2 / 2.1 |
| 1.5 s | 4.3 [2.7–5.8] (0.27) · 4.8 / 3.2 ✓ | 7.4 [5.4–9.3] (0.23) · 11.8 / 2.9 | 7.2 [5.0–8.3] (0.23) · 10.4 / 2.9 | 6.3 [4.7–7.9] (0.25) · 9.0 / 3.0 ✓ |
| 2 s | 2.8 [1.8–4.5] (0.30) · 2.7 / 3.6 ✓ | 6.3 [4.5–9.4] (0.25) · 9.0 / 3.5 ✓ | 5.2 [3.6–6.5] (0.26) · 7.5 / 3.4 ✓ | 5.1 [3.5–6.4] (0.27) · 6.4 / 3.5 ✓ |
| 3 s | 2.5 [1.3–3.7] (0.32) · 2.0 / 4.3 ✓ | 4.3 [2.7–5.9] (0.29) · 4.8 / 4.1 ✓ | 3.8 [2.3–5.4] (0.29) · 3.8 / 3.9 ✓ | 3.8 [2.2–5.1] (0.30) · 3.5 / 4.1 ✓ |
| assistant alone accepted | 0.2 / 0.3 / 0.2 / 0.7 / 1.1 (0.5 s / 1 s / 1.5 s / 2 s / 3 s) | | | |

## P5. Near-end sweep: the owner's voice turned down during the reply

Owner onset through x7: median / p90 ms · never % ‖ CAM++ on the raw audio, FR / FA at 0.29 % (EER) at 2 s · 3 s.

### media path (flat -40 dB)

| owner down | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| 0 dB | 308 / 673 · 0.0 ‖ 2.5 / 3.6 (2.8) · 2.0 / 4.4 (2.5) | 317 / 580 · 0.0 ‖ 9.0 / 3.5 (6.3) · 4.8 / 4.1 (4.3) | 311 / 677 · 0.0 ‖ 7.5 / 3.5 (5.4) · 3.8 / 4.0 (3.8) | 311 / 655 · 0.0 ‖ 6.3 / 3.5 (5.1) · 3.5 / 4.1 (3.8) |
| 6 dB | 306 / 673 · 0.0 ‖ 3.2 / 3.6 (3.2) · 2.5 / 4.4 (2.7) | 321 / 607 · 0.0 ‖ 19.0 / 2.9 (10.7) · 11.8 / 3.7 (7.8) | 329 / 811 · 1.4 ‖ 15.6 / 3.0 (8.8) · 8.6 / 3.7 (7.2) | 317 / 710 · 0.5 ‖ 12.6 / 3.2 (8.0) · 7.6 / 3.9 (6.3) |
| 12 dB | 304 / 655 · 0.0 ‖ 3.4 / 3.7 (3.6) · 2.5 / 4.4 (3.0) | 335 / 623 · 0.2 ‖ 37.8 / 2.4 (21.7) · 27.1 / 3.1 (17.2) | 452 / 1779 · 9.7 ‖ 31.0 / 2.1 (13.6) · 21.0 / 2.9 (10.9) | 328 / 840 · 3.3 ‖ 24.1 / 2.7 (14.0) · 16.9 / 3.5 (10.9) |
| 20 dB | 305 / 681 · 0.0 ‖ 5.9 / 3.6 (4.8) · 3.8 / 4.3 (4.1) | 405 / 914 · 1.6 ‖ 67.2 / 1.9 (35.5) · 58.1 / 2.5 (32.4) | 628 / 2471 · 45.2 ‖ 59.0 / 1.3 (27.6) · 49.5 / 1.7 (24.4) | 357 / 1010 · 15.6 ‖ 44.0 / 2.3 (25.2) · 37.2 / 2.9 (22.7) |

### call path, first reply (s1 < 500 Hz at -18 dB, then -40)

| owner down | clean | talker-near | road-5 | all |
|---|---|---|---|---|
| 0 dB | 340 / 509 · 0.0 ‖ 2.7 / 3.6 (2.8) · 2.0 / 4.3 (2.5) | 322 / 533 · 0.0 ‖ 9.0 / 3.5 (6.3) · 4.8 / 4.1 (4.3) | 317 / 654 · 0.0 ‖ 7.5 / 3.4 (5.2) · 3.8 / 3.9 (3.8) | 325 / 555 · 0.0 ‖ 6.4 / 3.5 (5.1) · 3.5 / 4.1 (3.8) |
| 6 dB | 339 / 506 · 0.0 ‖ 3.4 / 3.6 (3.4) · 2.5 / 4.4 (2.8) | 329 / 539 · 0.0 ‖ 19.0 / 2.9 (10.9) · 11.8 / 3.7 (7.9) | 342 / 806 · 1.1 ‖ 15.2 / 2.9 (8.4) · 9.3 / 3.8 (7.0) | 337 / 640 · 0.4 ‖ 12.5 / 3.1 (7.8) · 7.8 / 4.0 (6.3) |
| 12 dB | 339 / 512 · 0.0 ‖ 4.3 / 3.6 (4.1) · 2.9 / 4.4 (3.4) | 339 / 581 · 0.2 ‖ 38.2 / 2.5 (21.3) · 28.3 / 3.1 (17.0) | 435 / 1796 · 9.7 ‖ 30.8 / 2.1 (13.4) · 21.5 / 3.0 (11.3) | 353 / 778 · 3.3 ‖ 24.4 / 2.7 (14.0) · 17.6 / 3.5 (11.1) |
| 20 dB | 345 / 542 · 0.2 ‖ 6.8 / 3.6 (5.4) · 3.8 / 4.4 (4.3) | 395 / 781 · 1.4 ‖ 68.3 / 1.9 (35.7) · 59.3 / 2.4 (31.7) | 549 / 2245 · 44.8 ‖ 59.3 / 1.3 (28.3) · 50.2 / 1.6 (25.1) | 384 / 981 · 15.5 ‖ 44.8 / 2.3 (25.6) · 37.8 / 2.8 (22.8) |

## P6. The onset rule before SoftAgc against after it (SoftAgc's up to +20 dB, the tables above), owner at 0 dB

Without SoftAgc the rule sees the corpora's own levels: the owner's speech at median -24.8 dBFS (high-passed, over their 3.5 s).

### media path (flat -40 dB)

| measure | path | clean | talker-near | road-5 | all |
|---|---|---|---|---|---|
| owner: median / p90 ms · never % · something else first % | x7, after SoftAgc | 308 / 673 · 0.0 · 7.0 | 317 / 580 · 0.0 · 56.1 | 311 / 677 · 0.0 · 1.8 | 311 / 655 · 0.0 · 21.6 |
| owner: median / p90 ms · never % · something else first % | raw, after SoftAgc | 311 / 475 · 0.0 · 75.1 | 342 / 470 · 0.0 · 100.0 | 324 / 753 · 0.0 · 8.4 | 324 / 517 · 0.0 · 61.2 |
| owner: median / p90 ms · never % · something else first % | x7, before SoftAgc | 304 / 655 · 0.0 · 0.2 | 322 / 576 · 0.2 · 49.3 | 313 / 681 · 0.0 · 0.9 | 312 / 646 · 0.1 · 16.8 |
| owner: median / p90 ms · never % · something else first % | raw, before SoftAgc | 308 / 655 · 0.0 · 6.3 | 342 / 476 · 0.0 · 99.1 | 317 / 725 · 0.0 · 3.4 | 317 / 610 · 0.0 · 36.3 |
| echo alone, per minute | x7, after SoftAgc | 4.94 | 47.10 | 0.41 | 17.48 |
| echo alone, per minute | raw, after SoftAgc | 109.60 | 140.93 | 2.82 | 84.45 |
| echo alone, per minute | x7, before SoftAgc | 0.76 | 44.47 | 0.14 | 15.12 |
| echo alone, per minute | raw, before SoftAgc | 9.91 | 132.95 | 0.98 | 47.95 |
| stranger +0 dB: triggered % (median ms) | x7, after SoftAgc | 96.2 (309) | 99.8 (342) | 92.3 (338) | 96.1 (322) |
| stranger +0 dB: triggered % (median ms) | raw, after SoftAgc | 100.0 (311) | 100.0 (342) | 100.0 (324) | 100.0 (324) |
| stranger +0 dB: triggered % (median ms) | x7, before SoftAgc | 95.0 (308) | 99.8 (328) | 91.9 (343) | 95.6 (321) |
| stranger +0 dB: triggered % (median ms) | raw, before SoftAgc | 100.0 (308) | 100.0 (342) | 100.0 (317) | 100.0 (317) |
| stranger -6 dB: triggered % (median ms) | x7, after SoftAgc | 95.5 (310) | 99.8 (355) | 85.5 (406) | 93.6 (334) |
| stranger -6 dB: triggered % (median ms) | raw, after SoftAgc | 100.0 (311) | 100.0 (343) | 98.9 (381) | 99.6 (337) |
| stranger -6 dB: triggered % (median ms) | x7, before SoftAgc | 92.5 (306) | 99.3 (349) | 83.5 (395) | 91.8 (333) |
| stranger -6 dB: triggered % (median ms) | raw, before SoftAgc | 100.0 (309) | 100.0 (345) | 99.8 (355) | 99.9 (328) |

### call path, first reply (s1 < 500 Hz at -18 dB, then -40)

| measure | path | clean | talker-near | road-5 | all |
|---|---|---|---|---|---|
| owner: median / p90 ms · never % · something else first % | x7, after SoftAgc | 340 / 509 · 0.0 · 55.9 | 322 / 533 · 0.0 · 63.1 | 317 / 654 · 0.0 · 10.0 | 325 / 555 · 0.0 · 43.0 |
| owner: median / p90 ms · never % · something else first % | raw, after SoftAgc | 349 / 455 · 0.0 · 76.9 | 350 / 472 · 0.0 · 100.0 | 334 / 745 · 0.2 · 17.6 | 344 / 495 · 0.1 · 64.9 |
| owner: median / p90 ms · never % · something else first % | x7, before SoftAgc | 336 / 542 · 0.0 · 45.9 | 322 / 527 · 0.2 · 54.3 | 318 / 650 · 0.0 · 7.7 | 325 / 580 · 0.1 · 36.0 |
| owner: median / p90 ms · never % · something else first % | raw, before SoftAgc | 347 / 485 · 0.0 · 66.7 | 342 / 476 · 0.0 · 98.9 | 324 / 705 · 0.0 · 14.3 | 339 / 500 · 0.0 · 60.0 |
| echo alone, per minute after s1 (reply starts triggered in s1) | x7, after SoftAgc | 10.63 (s1 60.0 %) | 47.78 (s1 58.4 %) | 1.13 (s1 9.7 %) | 19.85 (s1 42.7 %) |
| echo alone, per minute after s1 (reply starts triggered in s1) | raw, after SoftAgc | 84.03 (s1 84.8 %) | 143.71 (s1 100.0 %) | 2.13 (s1 17.6 %) | 76.62 (s1 67.5 %) |
| echo alone, per minute after s1 (reply starts triggered in s1) | x7, before SoftAgc | 5.29 (s1 49.5 %) | 44.75 (s1 52.5 %) | 0.81 (s1 8.1 %) | 16.95 (s1 36.7 %) |
| echo alone, per minute after s1 (reply starts triggered in s1) | raw, before SoftAgc | 13.57 (s1 74.0 %) | 142.76 (s1 99.5 %) | 1.49 (s1 14.0 %) | 52.61 (s1 62.5 %) |
| stranger +0 dB: triggered % (median ms) | x7, after SoftAgc | 95.5 (340) | 100.0 (342) | 91.9 (349) | 95.8 (343) |
| stranger +0 dB: triggered % (median ms) | raw, after SoftAgc | 100.0 (349) | 100.0 (350) | 99.8 (334) | 99.9 (344) |
| stranger +0 dB: triggered % (median ms) | x7, before SoftAgc | 93.9 (336) | 100.0 (331) | 92.1 (356) | 95.3 (339) |
| stranger +0 dB: triggered % (median ms) | raw, before SoftAgc | 100.0 (347) | 100.0 (342) | 100.0 (324) | 100.0 (339) |
| stranger -6 dB: triggered % (median ms) | x7, after SoftAgc | 94.8 (340) | 100.0 (355) | 86.4 (402) | 93.7 (355) |
| stranger -6 dB: triggered % (median ms) | raw, after SoftAgc | 100.0 (347) | 100.0 (348) | 98.9 (411) | 99.6 (357) |
| stranger -6 dB: triggered % (median ms) | x7, before SoftAgc | 93.2 (344) | 99.8 (353) | 84.8 (423) | 92.6 (359) |
| stranger -6 dB: triggered % (median ms) | raw, before SoftAgc | 100.0 (354) | 100.0 (345) | 99.5 (381) | 99.8 (357) |

Raw-audio onset (no x7) in the sweep: median / p90 ms · never %

| arm | owner down | clean | talker-near | road-5 | all |
|---|---|---|---|---|---|
| media | 0 dB | 311 / 475 · 0.0 | 342 / 470 · 0.0 | 324 / 753 · 0.0 | 324 / 517 · 0.0 |
| media | 6 dB | 311 / 474 · 0.0 | 343 / 469 · 0.0 | 381 / 1014 · 1.1 | 337 / 650 · 0.4 |
| media | 12 dB | 312 / 471 · 0.0 | 343 / 471 · 0.0 | 565 / 2128 · 15.6 | 350 / 843 · 5.2 |
| media | 20 dB | 316 / 474 · 0.0 | 345 / 476 · 0.0 | 696 / 2057 · 59.7 | 346 / 680 · 19.9 |
| call-s1 | 0 dB | 349 / 455 · 0.0 | 350 / 472 · 0.0 | 334 / 745 · 0.2 | 344 / 495 · 0.1 |
| call-s1 | 6 dB | 347 / 455 · 0.0 | 348 / 473 · 0.0 | 411 / 1075 · 1.1 | 357 / 618 · 0.4 |
| call-s1 | 12 dB | 347 / 459 · 0.0 | 350 / 474 · 0.0 | 532 / 2112 · 15.6 | 370 / 829 · 5.2 |
| call-s1 | 20 dB | 351 / 473 · 0.0 | 353 / 476 · 0.0 | 575 / 2003 · 58.6 | 365 / 664 · 19.5 |
