# Indiag: Problem Statement

Status: draft v0.2, 2026-12-26

## Background

A driver notices that a vehicle behaves differently, for example after an accident or a repair:
changed pick-up, vibration or jolts at idle, or a different engine sound at cruise. Workshop
technicians may not observe or explain such symptoms for long enough to act on them.

Each user's vehicle, history and symptoms are held in their account on the server, not in this
repository. See the [profile template](../config/vehicle-profile.example.yaml).

## Problem

The symptoms are perceived but not measured. Without recorded evidence they are easy to dismiss,
hard to reproduce on demand, and cannot be traced to a component.

## Goal

Record vibration, sound and location during normal driving with no effort from the driver, analyse
the recordings on a server (a laptop for the proof of concept), and produce evidence that:

1. shows what the symptoms look like (frequencies, amplitudes, transients, operating condition),
2. ranks the powertrain components most likely to be producing each feature, with a stated confidence,
3. can be handed to a technician, and repeated after a repair to check whether it helped.

## What this system can and cannot do

- It can show **that** a frequency or jolt exists, **when** it occurs, and which rotating or firing
  frequencies it matches.
- It cannot by itself prove **which part is damaged**. Several components share a frequency (for
  example, everything bolted to the crankshaft turns at first order). Output is a ranked list of
  candidates, not a diagnosis.
- It cannot measure power or torque. Changes in pulling behaviour can only be studied indirectly,
  through acceleration at known engine load, which needs engine data (OBD-II).
- "Changed" has to be judged against a reference: an earlier recording, an identical vehicle, or the
  same vehicle after a repair.

## Safety note

Vibration or jolts after a collision can come from a damaged engine or transmission mount, among
other causes. A workshop can check mounts physically; this need not wait for the tool. If symptoms
worsen, warning lamps appear, or the vehicle loses power while driving, stop relying on data
collection and have it inspected.

## Stakeholders

- Drivers: users, observers of the symptoms, people who may be audible in recordings.
- Technician / workshop: consumer of the evidence report.
