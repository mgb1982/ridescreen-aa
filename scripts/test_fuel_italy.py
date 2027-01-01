"""python3 -m unittest scripts/test_fuel_italy.py   (no network)"""
import contextlib, datetime, importlib.util, io, json, os, tempfile, unittest

spec = importlib.util.spec_from_file_location("fuel_italy", os.path.join(os.path.dirname(os.path.abspath(__file__)), "fuel_italy.py"))
italy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(italy)

HEAD = "Estrazione del 2026-12-30\nidImpianto|Gestore|Bandiera|Tipo Impianto|Nome Impianto|Indirizzo|Comune|Provincia|Latitudine|Longitudine\n"
PRICES = "Estrazione del 2026-12-30\nidImpianto|descCarburante|prezzo|isSelf|dtComu\n"
NOW = datetime.datetime(2026, 12, 31, 12)


def built(stations, prices):
    return italy.tiles(HEAD + "\n".join(stations), PRICES + "\n".join(prices))


def rows(data):
    return [r for name in sorted(data["tiles"]) for r in data["tiles"][name]]


class ItalyTests(unittest.TestCase):
    milan = "1|Someone|Q8|Stradale|Name|gestori.prezzibenzina.it VIA  ROMA\t1|MILANO|MI|45.47|9.19"

    def test_the_row_is_the_one_the_released_apps_read(self):
        data = built([self.milan], ["1|Benzina|2.100|0|29/12/2026 10:30:06", "1|Benzina|1.8456|1|29/12/2026 10:30:05",
                                    "1|Gasolio|1.700|1|29/12/2026 10:30:05", "1|HiQ Perform+|2.05|1|29/12/2026 10:30:05"])
        self.assertEqual(data["t"], "30/12/2026 08:00:00")
        self.assertEqual(data["tiles"], {"181_36": [[45.47, 9.19, 1.846, "Q8", "VIA ROMA 1", "Milano", "", 2.05]]})
        self.assertNotIn("Someone", json.dumps(data))      # the manager may be a person

    def test_the_attended_price_only_where_there_is_no_other(self):
        self.assertEqual(rows(built([self.milan], ["1|Benzina|2.100|0|29/12/2026 10:30:06"]))[0][2], 2.1)

    def test_what_is_left_out(self):
        for price in ("1|Benzina|0.100|1|29/12/2026 10:30:05", "1|Benzina|9.999|1|29/12/2026 10:30:05",
                      "1|Benzina|1.8|1|20/12/2026 10:30:05", "1|Benzina||1|29/12/2026 10:30:05", "1|Gasolio|1.8|1|29/12/2026 10:30:05",
                      "1|Benzina|nan|1|29/12/2026 10:30:05", "1|Benzina|1.8|1|yesterday"):
            self.assertEqual(rows(built([self.milan], [price])), [], price)
        near = [f"{i}|X|Q8|Stradale|N|A|ALTAMURA|BA|40.8{i}|16.55" for i in range(2, 7)]
        prices = [f"{i}|Benzina|1.8|1|29/12/2026 10:30:05" for i in range(1, 10)]
        lost = built(near + ["7|X|Q8|Stradale|N|A|ALTAMURA|BA|45.5|12.0", "8|X|Q8|Stradale|N|A|CIRCELLO|BN||",
                             "9|X|Q8|Stradale|N|A|ROMA|RM|0|0"], prices)
        self.assertEqual(lost["stations"], 5)

    def test_a_bar_inside_a_text_does_not_lose_the_station(self):
        row = "1|X|Y|Esso|Stradale|Name|VIA ROMA|KM 3|MILANO|MI|45.47|9.19"
        self.assertEqual(rows(built([row], ["1|Benzina|1.8|1|29/12/2026 10:30:05"]))[0][3:6], ["Esso", "VIA ROMA KM 3", "Milano"])

    def data(self, day, asked_hours_ago, stations=20_000):
        return {"t": day, "asked": NOW.timestamp() - asked_hours_ago * 3600, "stations": stations, "tiles": {}}

    def choose(self, live, answer):
        def ask():
            if isinstance(answer, Exception):
                raise answer
            return dict(answer)
        with contextlib.redirect_stdout(io.StringIO()):
            return italy.choose(live, ask, NOW)

    def test_the_ministry_is_asked_only_now_and_then(self):
        recent, old = self.data("30/12/2026 08:00:00", 2), self.data("29/12/2026 08:00:00", 7)
        new = self.data("30/12/2026 08:00:00", 0)
        self.assertIs(self.choose(recent, AssertionError("asked")), recent)
        self.assertEqual(self.choose(old, new)["t"], new["t"])
        self.assertEqual(self.choose(None, new)["asked"], int(NOW.timestamp()))

    def test_when_the_ministry_fails_the_last_good_ones_stay_a_week(self):
        old, gone = self.data("28/12/2026 08:00:00", 20), self.data("20/12/2026 08:00:00", 20)
        for failure in (OSError("down"), self.data("30/12/2026 08:00:00", 0, stations=10), self.data("27/12/2026 08:00:00", 0)):
            self.assertIs(self.choose(old, failure), old)
        self.assertIsNone(self.choose(gone, OSError("down")))
        self.assertIsNone(self.choose(None, OSError("down")))

    def test_spains_tiles_are_never_touched(self):
        with tempfile.TemporaryDirectory() as site, tempfile.TemporaryDirectory() as folder:
            os.mkdir(os.path.join(site, "fuel"))
            spain = os.path.join(site, "fuel", "181_36.json")
            open(spain, "w").write("SPAIN")
            open(os.path.join(folder, italy.STATIONS), "w").write(HEAD + self.milan)
            open(os.path.join(folder, italy.PRICES), "w").write(PRICES + "1|Benzina|1.8|1|29/12/2026 10:30:05")
            with contextlib.redirect_stdout(io.StringIO()):
                italy.main(site, folder)
            self.assertEqual(open(spain).read(), "SPAIN")
            self.assertEqual(json.load(open(os.path.join(site, "fuel", "italy.json")))["stations"], 1)


if __name__ == "__main__":
    unittest.main()
