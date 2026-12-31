# Filter Wheels Implementation Plan
> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.
**Goal:** Reproduce approved picker for Valor/km and Região.
**Architecture:** Pure decimal draft state and reusable native dialog; MainActivity owns commits and GPS checks. SettingsManager atomically writes minimum and enabled.
**Tech Stack:** Kotlin, native Android views, SharedPreferences, JUnit and Node regression scripts.
**Spec:** docs/superpowers/specs/2026-12-31-filter-wheels-design.md
## Tasks
- [ ] Write failing wiring test and decimal draft tests, then implement pure decimal policy and custom wheel.
- [ ] Bind Valor/km switch transaction to dialog; remove duplicated preferences and preserve all other settings.
- [ ] Bind Região wheel to existing validated center/commit logic, preserving old values.
- [ ] Execute regressions, Android QA, independent review; release only after gates and report physical limits.
