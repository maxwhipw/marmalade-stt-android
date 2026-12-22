# The native sources setup.sh builds the venv from, read by setup.sh and patch-record.sh: a bump here makes
# every venv built before it stale (#304). The commits are the app's third_party/ submodules
# (tests/test_venv_check.py compares them).
SHERPA_TAG=v1.13.8
SHERPA_COMMIT=11afbd009a7f8c08f4bcf2fc1b265d0df4670fbf
# The kaldi-native-fbank version sherpa v1.13.8's cmake/kaldi-native-fbank.cmake pins.
KNF_TAG=v1.22.3
KNF_COMMIT=b09e686fe2084732ddd30d1ef80acfc0f13eaf01
