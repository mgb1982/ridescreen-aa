-- Which dash models connect (opt-in anonymous report): the model id the bike's pairing code gives (a number shared by
-- thousands of bikes, never a serial, MAC or Wi-Fi name), the screen size, and whether the picture reached the dash.
ALTER TABLE installs ADD COLUMN platform TEXT;  -- 'android' | 'ios'
ALTER TABLE installs ADD COLUMN dash TEXT;      -- model id as the dash reports it, validated (src/dashes.js)
ALTER TABLE installs ADD COLUMN dash_res TEXT;  -- '1024x464'
ALTER TABLE installs ADD COLUMN link TEXT;      -- best outcome seen for this dash: 'ok' | 'fail' | 'none'
