-- "Remove from Continue Watching": when a profile took a show (the series' row) or a film
-- off its Continue Watching. It stays off until something of it is played after that
-- time; nothing is cleared when it comes back, the time is only compared.
ALTER TABLE user_item_data ADD COLUMN continue_hidden_at TEXT;
