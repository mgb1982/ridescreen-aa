-- How far the connection with the dash got (opt-in anonymous report), so a failure can be told apart by stage.
ALTER TABLE installs ADD COLUMN step TEXT;  -- furthest seen for this dash: 'none' | 'qr' | 'try' | 'aa' | 'wifi' | 'dash' | 'picture'
