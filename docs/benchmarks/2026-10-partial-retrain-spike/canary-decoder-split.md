# Canary 1B v2 decoder by role, shipped decoder (prof1)

| audio s | steps | decoder ms | cross K/V | logits | self K/V | one-token proj. | other | decoder with cross K/V once |
|---|---|---|---|---|---|---|---|---|
| 2 | 26 | 1181 | 150 | 447 | 76 | 222 | 207 | 1035 |
| 5 | 33 | 1701 | 340 | 570 | 112 | 291 | 293 | 1371 |
| 11 | 60 | 3989 | 1264 | 1028 | 327 | 564 | 625 | 2747 |
| 19 | 100 | 9001 | 3790 | 1716 | 846 | 979 | 1379 | 5269 |
| 27 | 107 | 12157 | 5612 | 1991 | 982 | 1216 | 1882 | 6594 |

per step over all decodes: cross K/V 34.8 ms (42 %), logits 17.9 ms (21 %), other 13.6 ms (16 %), one-token projections 10.2 ms (12 %), self K/V 7.3 ms (9 %)

# int8 logits decoder (lg-int8p5, the run's last and warmest turn)

| audio s | steps | decoder ms | cross K/V | logits | self K/V | one-token proj. | other | decoder with cross K/V once |
|---|---|---|---|---|---|---|---|---|
| 5 | 33 | 1281 | 349 | 91 | 116 | 300 | 320 | 942 |
| 11 | 60 | 3593 | 1432 | 185 | 374 | 633 | 752 | 2184 |
| 19 | 100 | 10429 | 5002 | 510 | 1139 | 1287 | 2005 | 5476 |
| 27 | 107 | 14005 | 7832 | 428 | 1371 | 1404 | 2425 | 6247 |

per step over all decodes: cross K/V 49.1 ms (52 %), other 18.5 ms (20 %), one-token projections 12.1 ms (13 %), self K/V 10.1 ms (11 %), logits 4.0 ms (4 %)
