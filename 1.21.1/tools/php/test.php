<?php
declare(strict_types=1);
require_once __DIR__ . '/MeowArchiveDecoder.php';

function checkMeowArchive(bool $ok, string $message): void
{
    if (!$ok) throw new RuntimeException($message);
}

// Captured from StructureHtmlPacker.pack, UTF-8 text wrapped in Base64 for source control.
$blob = base64_decode('H8aAwoHEgMOADkMTWwk9YgZYXGZ+Gg8IJwkOKicubTUEDC8wKs6Ze3YOUSEKNlo6LklDIRI6CXwVBGM1dx0aOGc/XytyIlwMbR0HxoZiWjZJw55BBydoayBLb00+RV5LYkNmLnUFb20hMnowdnhKYmZYWD5lfk1nTyRZUSECEi1dBSwuSENQLzMKQDYVLix6OV9ZMjMKRV0ORVIpcCZhAg5BEHgUficKLBUvOAoWddapUmEpRmBZxoFyOHRIPmATAx1TCmdATlY5RAcuJls9xa1ROARWUWRVOTteBTkDd2B9FMqmLFI6EwovHXhlVF1AwoA=', true);
$file = tempnam(sys_get_temp_dir(), 'meowarchive');
try {
    $rows = [
        ['name' => '厅', 'encoding' => 'meowarchive-v1', 'structure' => $blob],
        ['registerName' => 'example:hall', 'encoding' => 'meowarchive-v1', 'data' => $blob],
        ['structure' => ['id' => 'old', 'blocks' => [[0,0,0,0]], 'blockEntities' => new stdClass()]],
        ['structure' => new stdClass()],
    ];
    $lines = array_map('json_encode', $rows);
    file_put_contents($file, "\xef\xbb\xbf" . implode("\r\n", $lines));
    $read = iterator_to_array(MeowArchiveDecoder::readJsonl($file));
    checkMeowArchive(count($read) === 4 && $read[1]['name'] === '厅', 'row names');
    foreach ([$read[1], $read[2], $blob] as $input) {
        $meta = MeowArchiveDecoder::metadata($input);
        checkMeowArchive($meta['blockCount'] === 2 && $meta['stateCount'] === 1, 'metadata');
        $model = MeowArchiveDecoder::decode($input);
        checkMeowArchive($model['id'] === 'example:hall', 'model id');
        checkMeowArchive($model['blocks'] === [[0,0,0,0], [1,0,1,0,1]], 'blocks');
        checkMeowArchive(count($model['states'][0]->q) === 23 && $model['extra'][0] == -1, 'geometry');
        $png = base64_decode(explode(',', $model['atlasImage'], 2)[1], true);
        checkMeowArchive(substr($png, 1, 3) === 'PNG', 'atlas');
    }
    checkMeowArchive(MeowArchiveDecoder::metadata($read[3])['blockCount'] === 1, 'old row');
    checkMeowArchive(strpos(MeowArchiveDecoder::decodeJson($read[3]), '"blockEntities":{}') !== false, 'empty object');
    checkMeowArchive(MeowArchiveDecoder::decodeJson($read[4]) === '{}', 'placeholder');
    foreach (['', substr($blob, 0, 20), ['encoding'=>'unknown','data'=>$blob]] as $bad) {
        try {
            MeowArchiveDecoder::decode($bad);
            throw new RuntimeException('Corrupt model accepted');
        } catch (UnexpectedValueException $expected) {}
    }
    // Two identical 16 x 256 x 16 sections, one full-length run and one reference.
    $terrain = ['encoding'=>'meowarchive-v1','data'=>base64_decode('XEAgwoAgCMKEDmM+OCtgJWVHAkRaUgVCaQvNphMuSmNQAnFCEMOrKnB5Lhs7JUxZdic/ESYPMAx1MB9gGgpBfw4Tw6MqemRhJXZhBX5GIHFSLWQ7bxUDcyJcW0QtXUV5I39PQEgjCWZTBH9oWlgFJg57IkQlP0cMZRlXJSp7CRInGis+dGJ6DiA7dnxKDxvIn2dtP38HRzNeaRoSCUFmQGRjFCF8bytMSDhESBBpYD1OD8WdFsKA', true)];
    $decoded = MeowArchiveDecoder::decode($terrain);
    checkMeowArchive(MeowArchiveDecoder::metadata($terrain)['blockCount'] === 131072, 'terrain metadata');
    checkMeowArchive($decoded['terrainTiles']['count'] === 131072 && !isset($decoded['blocks']), 'terrain tiles');
    checkMeowArchive(MeowArchiveDecoder::metadata($decoded)['blockCount'] === 131072, 'terrain JSON');
    echo "OK\n";
} finally {
    unlink($file);
}
