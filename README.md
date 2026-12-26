# Indiag

Inertial and acoustic logging for diagnosing vehicle powertrain symptoms. A phone records
vibration, sound and location; a laptop analyses the data.

- [Problem statement](docs/01-problem-statement.md)
- [Requirements](docs/02-requirements.md)
- [Open questions](docs/open-questions.md)
- [Device owner migration](docs/03-device-owner-migration.md)

## Contributing

Work on a branch and open a pull request. `main` accepts only pull requests whose CI passes.

Run the checks locally:

```
python -m unittest discover -s tests
python tools/check_repo.py
```
