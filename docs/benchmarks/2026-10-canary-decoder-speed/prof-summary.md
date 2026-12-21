# Profiled turn of the new files (#117): ort_profile.py and canary_decoder_split.py

```
## canary-1b-v2-kv8: 13 decodes (decoder)
| audio s | encoder ms | decoder ms (runs) | joiner ms (runs) | decode ms | outside ORT ms | encoder share |
|---|---|---|---|---|---|---|
| 5 | 1350 | 1075 (33) | 0 (0) | 2565 | 14 | 53 % |
| 11 | 3004 | 2512 (60) | 0 (0) | 5541 | 32 | 54 % |
| 19 | 5017 | 5425 (100) | 0 (0) | 10603 | 57 | 47 % |
| 27 | 6813 | 6017 (107) | 0 (0) | 12880 | 71 | 53 % |
encoder parts: pre_encode 4.3 %, other 0.1 %, 32 layers 95.6 % (each 2.9–4.0 %)
encoder ops: DynamicQuantizeMatMul 36.5 %, Conv 29.8 %, MatMulIntegerToFloat 11.1 %, MatMul 7.9 %, LayerNormalization 2.8 %, QuickGelu 2.8 %, Transpose 1.3 %, Where 1.1 %
decoder top nodes:
      4935 ms  11.7 %  x933  logits_matmulinteger  in [[16384, 1024], [1024, 1]]
       593 ms   1.4 %  x933  node_MatMul_367_quant  in [[1, 1, 1024], []]
       593 ms   1.4 %  x933  node_MatMul_169_quant  in [[1, 1, 1024], []]
       592 ms   1.4 %  x933  node_MatMul_301_quant  in [[1, 1, 1024], []]
       591 ms   1.4 %  x933  node_MatMul_433_quant  in [[1, 1, 1024], []]
       590 ms   1.4 %  x933  node_MatMul_499_quant  in [[1, 1, 1024], []]
       590 ms   1.4 %  x933  node_MatMul_235_quant  in [[1, 1, 1024], []]
       590 ms   1.4 %  x933  node_MatMul_103_quant  in [[1, 1, 1024], []]
       587 ms   1.4 %  x933  node_MatMul_36_quant  in [[1, 1, 1024], []]
       585 ms   1.4 %  x933  node_MatMul_171_quant  in [[1, 1, 1024], []]
       585 ms   1.4 %  x933  node_MatMul_303_quant  in [[1, 1, 1024], []]
       584 ms   1.4 %  x933  node_MatMul_369_quant  in [[1, 1, 1024], []]
## canary-180m-flash-kv8: 13 decodes (decoder)
| audio s | encoder ms | decoder ms (runs) | joiner ms (runs) | decode ms | outside ORT ms | encoder share |
|---|---|---|---|---|---|---|
| 5 | 242 | 494 (38) | 0 (0) | 745 | 10 | 32 % |
| 11 | 488 | 1332 (79) | 0 (0) | 1843 | 26 | 26 % |
| 19 | 977 | 2866 (127) | 0 (0) | 3907 | 45 | 25 % |
| 27 | 1660 | 3626 (137) | 0 (0) | 5344 | 58 | 31 % |
encoder parts: pre_encode 18.3 %, other 2.8 %, 17 layers 78.9 % (each 4.6–4.7 %)
encoder ops: ConvInteger 30.1 %, DynamicQuantizeMatMul 23.5 %, MatMul 9.5 %, MatMulIntegerToFloat 8.8 %, QuickGelu 3.2 %, LayerNormalization 2.9 %, Cast 2.9 %, Add 2.8 %
decoder top nodes:
      1229 ms   5.2 %  x1181  logits_matmulinteger  in [[5248, 1024], [1024, 1]]
       833 ms   3.5 %  x1181  node_MatMul_300_quant  in [[1, 1, 1024], []]
       832 ms   3.5 %  x1181  node_MatMul_95_quant  in [[1, 1, 1024], []]
       830 ms   3.5 %  x1181  node_MatMul_400_quant  in [[1, 1, 1024], []]
       830 ms   3.5 %  x1181  node_MatMul_200_quant  in [[1, 1, 1024], []]
       825 ms   3.5 %  x1181  node_MatMul_303_quant  in [[1, 1, 1024], []]
       823 ms   3.5 %  x1181  node_MatMul_98_quant  in [[1, 1, 1024], []]
       822 ms   3.5 %  x1181  node_MatMul_203_quant  in [[1, 1, 1024], []]
       821 ms   3.5 %  x1181  node_MatMul_403_quant  in [[1, 1, 1024], []]
       600 ms   2.5 %  x1181  node_MatMul_366/MatMulScaleFusion/  in [[1, 8, 1, 128], [1, 8, 128, 336]]
       599 ms   2.5 %  x1181  node_MatMul_266/MatMulScaleFusion/  in [[1, 8, 1, 128], [1, 8, 128, 336]]
       589 ms   2.5 %  x1181  node_MatMul_166/MatMulScaleFusion/  in [[1, 8, 1, 128], [1, 8, 128, 336]]

## canary_decoder_split.py (c1b)
| audio s | steps | decoder ms | cross K/V | logits | self K/V | one-token proj. | other | decoder with cross K/V once |
|---|---|---|---|---|---|---|---|---|
| 5 | 33 | 1075 | 0 | 115 | 152 | 358 | 335 | 1075 |
| 11 | 60 | 2512 | 0 | 248 | 492 | 722 | 824 | 2512 |
| 19 | 100 | 5425 | 0 | 616 | 1128 | 1207 | 2026 | 5425 |
| 27 | 107 | 6017 | 0 | 683 | 1255 | 1301 | 2305 | 6017 |

per step over all decodes: other 18.3 ms (40 %), one-token projections 11.9 ms (26 %), self K/V 10.2 ms (22 %), logits 5.6 ms (12 %)
## canary_decoder_split.py (c180)
| audio s | steps | decoder ms | cross K/V | logits | self K/V | one-token proj. | other | decoder with cross K/V once |
|---|---|---|---|---|---|---|---|---|
| 5 | 38 | 494 | 0 | 39 | 72 | 161 | 164 | 494 |
| 11 | 79 | 1332 | 0 | 82 | 285 | 378 | 452 | 1332 |
| 19 | 127 | 2866 | 0 | 135 | 736 | 626 | 1144 | 2866 |
| 27 | 137 | 3626 | 0 | 176 | 1034 | 744 | 1378 | 3626 |

per step over all decodes: other 8.3 ms (41 %), self K/V 5.7 ms (28 %), one-token projections 5.1 ms (25 %), logits 1.2 ms (6 %)
```
