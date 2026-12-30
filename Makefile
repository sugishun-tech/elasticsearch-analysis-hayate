PYTHON ?= python3
ES ?=
VERSION := $(strip $(shell cat VERSION))
BUILD = $(PYTHON) tools/build.py $(if $(ES),--es $(ES))

.PHONY: all build test parity smoke clean
all: build
build:
	$(BUILD)
test:
	$(BUILD) --test
parity:
	$(BUILD) --test --hayate "$(or $(HAYATE),../hayate)" $(if $(CORPUS),--corpus "$(CORPUS)")
smoke: test
	@test -n "$(ES)" && test -n "$(ES_HOME)" || { echo "Specify ES=8 or ES=9 and ES_HOME=/path/to/fresh/tar/distribution"; exit 1; }
	$(PYTHON) tools/smoke.py "$(ES_HOME)" "build/distributions/analysis-hayate-$(VERSION)-es$(ES).zip"
clean:
	rm -rf build
