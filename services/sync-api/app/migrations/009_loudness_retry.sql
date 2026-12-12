-- 008's first version looked for the files under made-up paths and recorded every song as "file not found";
-- forget those so the songs are measured again (now read through Navidrome).
DELETE FROM song_loudness WHERE error = 'file not found';
