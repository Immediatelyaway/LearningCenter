ALTER TABLE video
    ADD COLUMN media_kind VARCHAR(12) NOT NULL DEFAULT 'VIDEO',
    ADD COLUMN audio_sample_rate INT NULL,
    ADD COLUMN audio_channels INT NULL,
    ADD COLUMN audio_waveform JSON NULL;
