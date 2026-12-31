<?php
declare(strict_types=1);

/**
 * MeowArchive JSONL and HTML #blob reader. PHP 7.3+, 64 bit, JSON + zlib.
 * Keep the original row for storage. Never trim a decoded payload string.
 * Models are arrays at the top level. Nested JSON objects remain stdClass so {} survives re-encoding.
 */
final class MeowArchiveDecoder
{
    public const ENCODING = 'meowarchive-v1';
    private const LIMIT = 67108864;
    private const EXTRAS = ['extra', 'extraAlpha', 'entityExtra', 'entityAlpha'];
    private $bytes;
    private $cursor;
    private $meta;

    /** Yields original rows indexed by 1-based line number, without expanding the model. */
    public static function readJsonl(string $path, int $maxLine = 67108864): Generator
    {
        if ($maxLine < 1 || $maxLine > 1073741824) throw new InvalidArgumentException('Invalid line limit');
        if (!stream_is_local($path) || !is_file($path)) throw new InvalidArgumentException('Expected a local JSONL file');
        $fp = fopen($path, 'rb');
        if (!$fp) throw new RuntimeException('Cannot open JSONL file');
        try {
            $number = 0;
            // fgets may allocate its entire length argument even for tiny records.
            $chunkSize = min(65537, $maxLine + 2);
            while (($line = fgets($fp, $chunkSize)) !== false) {
                ++$number;
                while (strlen($line) <= $maxLine && substr($line, -1) !== "\n") {
                    $chunk = fgets($fp, $chunkSize);
                    if ($chunk === false) break;
                    $line .= $chunk;
                }
                if (strlen($line) > $maxLine) throw new LengthException("Line $number is too large");
                if ($number === 1 && substr($line, 0, 3) === "\xef\xbb\xbf") $line = substr($line, 3);
                if (trim($line) === '') continue;
                try {
                    $row = json_decode($line, false, 512, JSON_THROW_ON_ERROR);
                } catch (JsonException $e) {
                    throw new UnexpectedValueException("Invalid JSON on line $number", 0, $e);
                }
                unset($line);
                if (!is_object($row)) throw new UnexpectedValueException("Expected an object on line $number");
                yield $number => (array) $row;
                unset($row);
            }
            if (!feof($fp)) throw new RuntimeException('Cannot read JSONL file');
        } finally {
            fclose($fp);
        }
    }

    /** Accepts a JSONL row, its structure/data field, a legacy model or an HTML blob. */
    private static function payload($input)
    {
        if (is_object($input)) $input = (array) $input;
        if (is_array($input) && !isset($input['states']) &&
            (array_key_exists('structure', $input) || array_key_exists('data', $input))) {
            if (isset($input['encoding']) && $input['encoding'] !== self::ENCODING) {
                throw new UnexpectedValueException('Unknown JSONL encoding');
            }
            $packed = isset($input['encoding']);
            $input = $input['structure'] ?? $input['data'] ?? null;
            if ($packed && !is_string($input)) throw new UnexpectedValueException('Expected compressed text');
        }
        if (is_object($input)) $input = (array) $input;
        if (!is_string($input) && !is_array($input)) throw new UnexpectedValueException('Missing model');
        return $input;
    }

    /** Stops after the metadata prefix. Does not verify the rest of the stream. */
    public static function metadata($input, int $limit = self::LIMIT): array
    {
        $value = self::payload($input);
        if (is_string($value)) {
            $meta = (new self($value, true, $limit))->meta;
        } else {
            $meta = $value;
            if (isset($meta['blocks'])) $meta['blockCount'] = count($meta['blocks']);
            if (isset($meta['terrainTiles'])) {
                $tiles = (array) $meta['terrainTiles'];
                $meta['blockCount'] = $tiles['count'] ?? 0;
            }
            unset($meta['blocks'], $meta['atlasImage'], $meta['terrainTiles']);
        }
        if (isset($meta['states'])) $meta['stateCount'] = count($meta['states']);
        unset($meta['states'], $meta['qvals'], $meta['qB'], $meta['hasFifth']);
        foreach (self::EXTRAS as $key) unset($meta[$key]);
        return $meta;
    }

    public static function decode($input, int $limit = self::LIMIT): array
    {
        $payload = self::payload($input);
        if (is_array($payload)) return $payload;
        $reader = new self($payload, false, $limit);
        $model = $reader->restore();
        if (is_array($input) && isset($input['exporterVersion'])) {
            $model['exporterVersion'] = $input['exporterVersion'];
        }
        return $model;
    }

    public static function decodeJson($input, int $limit = self::LIMIT): string
    {
        return json_encode((object) self::decode($input, $limit),
            JSON_THROW_ON_ERROR | JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    }

    private function __construct(string $text, bool $partial, int $limit)
    {
        $this->bytes = (new MeowArchiveLzma())->unpack($text, $partial, $limit);
        $length = unpack('V', $this->bytes, 3)[1];
        $this->cursor = 7 + $length;
        $meta = json_decode(substr($this->bytes, 7, $length), false, 512, JSON_THROW_ON_ERROR);
        if (!is_object($meta) || !is_array($meta->states ?? null) || !is_array($meta->size ?? null)
            || count($meta->size) !== 3 || ($meta->qB ?? null) !== 2) {
            throw new UnexpectedValueException('Unsupported model metadata');
        }
        $this->meta = (array) $meta;
    }

    private function reserve(int $length): int
    {
        $pos = $this->cursor;
        if ($length < 0 || $length > strlen($this->bytes) - $pos) {
            throw new UnexpectedValueException('Truncated structure container');
        }
        $this->cursor += $length;
        return $pos;
    }

    private static function countField($value, int $max): int
    {
        if (!is_int($value) || $value < 0 || $value > $max) {
            throw new UnexpectedValueException('Invalid or oversized model field');
        }
        return $value;
    }

    private function varint(): int
    {
        $v = 0;
        for ($shift = 0; $shift <= 28; $shift += 7) {
            $b = ord($this->bytes[$this->reserve(1)]);
            if ($shift === 28 && $b > 15) break;
            $v |= ($b & 127) << $shift;
            if ($b < 128) return $v;
        }
        throw new UnexpectedValueException('Invalid varint');
    }

    private function restore(): array
    {
        $m = $this->meta;
        $n = self::countField($m['qvals'] ?? null, 65536);
        $pos = $this->reserve(4 * $n);
        $values = $n ? unpack("g$n", $this->bytes, $pos) : [];
        foreach ($m['states'] as $i => $sm) {
            $count = self::countField($sm->n ?? null, 16777216);
            $pos = $this->reserve(2 * $count);
            $state = $sm->r ?? new stdClass();
            if (!is_object($state)) throw new UnexpectedValueException('Invalid state');
            if (isset($sm->id)) $state->id = $sm->id;
            $state->translucent = !empty($sm->t);
            $state->q = [];
            for ($j = 0; $j < $count; ++$j, $pos += 2) {
                $index = unpack('v', $this->bytes, $pos)[1] + 1;
                if (!isset($values[$index])) throw new UnexpectedValueException('Invalid quad index');
                $state->q[] = $values[$index];
            }
            $m['states'][$i] = $state;
        }
        unset($values);
        $lengths = [];
        foreach (self::EXTRAS as $key) {
            if (!isset($m[$key])) continue;
            $lengths[$key] = self::countField($m[$key], min(16777216, strlen($this->bytes) - $this->cursor));
            $m[$key] = array_fill(0, $lengths[$key], 0);
        }
        // Four passes share the previous coordinate across all meshes in each axis.
        for ($pass = 0; $pass < 4; ++$pass) {
            $previous = 0;
            foreach ($lengths as $key => $length) {
                for ($i = 0; $i < $length; ++$i) {
                    $field = $i % 23;
                    $axis = $field < 20 ? min($field % 5, 3) : 3;
                    if ($pass !== $axis) continue;
                    $v = $this->varint();
                    if ($axis < 3) {
                        $previous += ($v >> 1) ^ (-($v & 1));
                        $v = $previous;
                    }
                    $m[$key][$i] = $v / 10000;
                }
            }
        }
        // The writer omits zero-length mesh streams from the container.
        foreach (['extra' => 'extraAlpha', 'entityExtra' => 'entityAlpha'] as $base => $alpha) {
            if (isset($m[$base]) || isset($m[$alpha])) {
                $m[$base] = $m[$base] ?? [];
                $m[$alpha] = $m[$alpha] ?? [];
            }
        }
        if (ord($this->bytes[1]) === 13) {
            $m['terrainTiles'] = $this->terrainTiles($m);
        } else {
            $m['blocks'] = $this->blocks($m);
        }
        $m['atlasImage'] = $this->atlas($m['atlas'] ?? null);
        if ($this->cursor !== strlen($this->bytes)) throw new UnexpectedValueException('Unexpected trailing model bytes');
        unset($m['blockCount'], $m['hasFifth'], $m['qB'], $m['qvals'], $m['atlasBytes'], $m['atlasRaw']);
        return $m;
    }
    /** Restore the compact standalone JSON without allocating millions of PHP block arrays. */
    private function terrainTiles(array $meta): array
    {
        [$w, $h, $d] = $meta['size'];
        self::countField($w, 512);
        self::countField($d, 512);
        self::countField($h, 256);
        if (!$w || !$h || !$d || $w % 16 || $d % 16 || $w * $h * $d > 33554432) throw new UnexpectedValueException('Invalid terrain size');
        $n = $this->varint();
        $p = $this->reserve($n);
        $end = $this->cursor;
        $states = count($meta['states']);
        $totals = [];
        $count = 0;
        $hasHidden = false;
        for ($i = 0; $i < intdiv($w * $d, 256); $i++) {
            $used = 0;
            for ($at = 0; $at < $h * 256; $at += $run) {
                $run = 0;
                for ($shift = 0; ; $shift += 7) {
                    if ($p >= $end || $shift > 14) throw new UnexpectedValueException('Invalid terrain length');
                    $b = ord($this->bytes[$p++]);
                    $run |= ($b & 127) << $shift;
                    if ($b < 128) break;
                }
                $code = $this->varint();
                if (!$run) {
                    if ($at || $code >= $i) throw new UnexpectedValueException('Invalid terrain reference');
                    $used = $totals[$code];
                    break;
                }
                if ($at + $run > $h * 256 || $code === 1 || ($code >> 1) > $states) {
                    throw new UnexpectedValueException('Invalid terrain run');
                }
                if ($code) $used += $run;
                if ($code & 1) $hasHidden = true;
            }
            $totals[] = $used;
            $count += $used;
        }
        if ($p !== $end || $count !== $meta['blockCount']) throw new UnexpectedValueException('Invalid terrain count');
        return ['version' => 1, 'count' => $count, 'hidden' => $hasHidden,
                'lengths' => base64_encode(substr($this->bytes, $end - $n, $n)),
                'values' => base64_encode(substr($this->bytes, $end, $this->cursor - $end))];
    }

    private function blocks(array $meta): array
    {
        foreach ($meta['size'] as $dimension) self::countField($dimension, 2147483647);
        [$w, $h, $d] = $meta['size'];
        $volume = $w * $h * $d;
        if ($volume > 2147483647) throw new LengthException('Invalid volume');
        $count = self::countField($meta['blockCount'] ?? null, min($volume, 4194304));
        $states = count($meta['states']);
        $columns = ord($this->bytes[1]) === 12;
        $pos = -1;
        $blocks = [];
        if ($columns) {
            $gaps = unpack('V', $this->bytes, $this->reserve(4))[1];
            if ($gaps > $count) throw new UnexpectedValueException('Invalid gap count');
            $gap = $this->reserve($gaps * 4);
        } else {
            // Two parallel cursors avoid allocating a second array of every position.
            $positions = $this->cursor;
            for ($i = 0; $i < $count; ++$i) $this->varint();
        }
        for ($i = 0; $i < $count; ++$i) {
            if ($columns) {
                $code = ord($this->bytes[$this->reserve(1)]);
                if (!$code) {
                    if (--$gaps < 0) throw new UnexpectedValueException('Missing column gap');
                    $pos += unpack('V', $this->bytes, $gap)[1];
                    $gap += 4;
                    $code = ord($this->bytes[$this->reserve(1)]);
                }
                if ($code >= 128) $code = ($code - 128) * 256 + ord($this->bytes[$this->reserve(1)]);
                $state = $code - 1;
                ++$pos;
                $column = intdiv($pos, $h);
                $x = intdiv($column, $d);
                $z = $column % $d;
                $y = $pos % $h;
            } else {
                $state = $this->varint();
                $next = $this->cursor;
                $this->cursor = $positions;
                $pos += 1 + $this->varint();
                $positions = $this->cursor;
                $this->cursor = $next;
                $x = $pos % $w;
                $z = intdiv($pos, $w) % $d;
                $y = intdiv($pos, $w * $d);
            }
            if ($pos >= $volume || $state < 0 || $state >= 2 * $states) {
                throw new UnexpectedValueException('Invalid block position or state');
            }
            $block = $state < $states ? [$x, $y, $z, $state] : [$x, $y, $z, $state - $states, 1];
            if ($columns) $blocks[($y * $d + $z) * $w + $x] = $block;
            else $blocks[] = $block;
        }
        if ($columns) {
            if ($gaps) throw new UnexpectedValueException('Unused column gaps');
            ksort($blocks, SORT_NUMERIC);
            return array_values($blocks);
        }
        return $blocks;
    }

    private static function chunk(string $name, string $data): string
    {
        return pack('N', strlen($data)) . $name . $data . pack('N', crc32($name . $data));
    }

    private function atlas($atlas): string
    {
        $w = self::countField($atlas->w ?? null, 65536);
        $h = self::countField($atlas->h ?? null, 65536);
        if (!$w || !$h || $w % 16 || $h % 16 || $w * $h > 16777216) {
            throw new UnexpectedValueException('Invalid atlas dimensions');
        }
        $n = unpack('v', $this->bytes, $this->reserve(2))[1];
        $map = $this->reserve(intdiv($w * $h, 256) * 2);
        $indices = $this->reserve($n * 256);
        $tiles = [];
        for ($i = 0; $i < $n; ++$i) {
            $palette = [];
            $tile = '';
            for ($j = 0; $j < 256; ++$j) {
                $index = ord($this->bytes[$indices++]);
                if ($index === count($palette)) $palette[] = substr($this->bytes, $this->reserve(4), 4);
                if (!isset($palette[$index])) throw new UnexpectedValueException('Invalid palette index');
                $tile .= $palette[$index];
            }
            $tiles[] = $tile;
        }
        // Encode RGBA rows as PNG without GD. The PNG filter byte is zero.
        $png = "\x89PNG\r\n\x1a\n" . self::chunk('IHDR', pack('NNCCCCC', $w, $h, 8, 6, 0, 0, 0));
        $z = deflate_init(ZLIB_ENCODING_DEFLATE);
        for ($y = 0; $y < $h; $y += 16) {
            $rows = array_fill(0, 16, "\0");
            for ($x = 0; $x < $w; $x += 16) {
                $id = unpack('v', $this->bytes, $map)[1];
                $map += 2;
                if (!isset($tiles[$id])) throw new UnexpectedValueException('Invalid atlas tile');
                for ($r = 0; $r < 16; ++$r) $rows[$r] .= substr($tiles[$id], 64 * $r, 64);
            }
            $part = deflate_add($z, implode('', $rows), $y + 16 === $h ? ZLIB_FINISH : ZLIB_NO_FLUSH);
            if ($part === false) throw new RuntimeException('PNG compression failed');
            if ($part !== '') $png .= self::chunk('IDAT', $part);
        }
        return 'data:image/png;base64,' . base64_encode($png . self::chunk('IEND', ''));
    }
}

/** Decoder for the known-size raw LZMA1 stream written by StructureHtmlPacker. */
final class MeowArchiveLzma
{
    private $input;
    private $cursor = 0;
    private $buffer = 0;
    private $bits = 0;
    private $prob;
    private $range = 0xffffffff;
    private $code;

    // safeEncode uses either seven ASCII bits or a two-byte UTF-8 escape carrying 16 bits.
    private function byte(): int
    {
        while ($this->bits < 8) {
            if (!isset($this->input[$this->cursor])) {
                throw new UnexpectedValueException('Truncated compressed payload');
            }
            $n = ord($this->input[$this->cursor++]);
            if ($n < 128) {
                if ($n === 0 || $n === 13 || $n === 60) {
                    throw new UnexpectedValueException('Invalid safeEncode character');
                }
                $this->buffer = ($this->buffer << 7) | $n;
                $this->bits += 7;
            } else {
                $low = ord($this->input[$this->cursor++] ?? "\0");
                if ($n < 194 || $n > 217 || ($low & 192) !== 128) {
                    throw new UnexpectedValueException('Invalid safeEncode escape');
                }
                $v = (($n & 31) << 6 | ($low & 63)) - 128;
                $prefix = [0, 13, 60][$v >> 9];
                $this->buffer = ($this->buffer << 16) | ($prefix << 9) | ($v & 511);
                $this->bits += 16;
            }
        }
        $this->bits -= 8;
        $result = $this->buffer >> $this->bits;
        $this->buffer &= (1 << $this->bits) - 1;
        return $result;
    }

    private function normalize(): void
    {
        if ($this->range < 0x1000000) {
            $this->range <<= 8;
            $this->code = ($this->code << 8) | $this->byte();
        }
    }

    private function bit(int $index): int
    {
        $p = $this->prob[$index];
        $split = ($this->range >> 11) * $p;
        if ($this->code < $split) {
            $this->prob[$index] += (2048 - $p) >> 5;
            $this->range = $split;
            $digit = 0;
        } else {
            $this->prob[$index] -= $p >> 5;
            $this->code -= $split;
            $this->range -= $split;
            $digit = 1;
        }
        $this->normalize();
        return $digit;
    }

    private function tree(int $base, int $depth, bool $reverse = false): int
    {
        $node = 1;
        $value = 0;
        for ($i = 0; $i < $depth; ++$i) {
            $bit = $this->bit($base + $node);
            $node = $node * 2 + $bit;
            $value |= $bit << $i;
        }
        return $reverse ? $value : $node - (1 << $depth);
    }

    private function length(int $base, int $pos): int
    {
        if (!$this->bit($base)) return 2 + $this->tree($base + 2 + 8 * $pos, 3);
        if (!$this->bit($base + 1)) return 10 + $this->tree($base + 34 + 8 * $pos, 3);
        return 18 + $this->tree($base + 66, 8);
    }

    private function distance(int $length): int
    {
        $slot = $this->tree(788 + min($length - 2, 3) * 64, 6);
        if ($slot < 4) return $slot + 1;
        $shift = ($slot >> 1) - 1;
        $d = (2 + ($slot & 1)) << $shift;
        if ($slot < 14) return $d + 1 + $this->tree(1044 + $d - $slot - 1, $shift, true);
        for ($i = $shift - 1; $i >= 4; --$i) {
            $this->range >>= 1;
            if ($this->code >= $this->range) {
                $this->code -= $this->range;
                $d += 1 << $i;
            }
            $this->normalize();
        }
        return $d + $this->tree(1158, 4, true) + 1;
    }

    public function unpack(string $text, bool $metadataOnly, int $limit): string
    {
        if (PHP_INT_SIZE < 8) throw new RuntimeException('64-bit PHP required');
        $this->input = $text;
        $this->cursor = $this->buffer = $this->bits = 0;
        $this->range = 0xffffffff;
        $size = 0;
        for ($i = 0; $i < 4; ++$i) $size |= $this->byte() << (8 * $i);
        $lc = $this->byte();
        $pb = $this->byte();
        if ($this->byte() !== 0 || $lc > 3 || $pb > 2 || $size < 7 || $size > $limit) {
            throw new UnexpectedValueException('Unsupported LZMA header or output size');
        }
        $this->code = 0;
        for ($i = 0; $i < 4; ++$i) $this->code = ($this->code << 8) | $this->byte();
        $this->prob = array_fill(0, 8000, 1024);
        $out = '';
        $state = 0;
        $dist = [1, 1, 1, 1];
        $target = 7;
        while (($offset = strlen($out)) < $target) {
            $pos = $offset & ((1 << $pb) - 1);
            if (!$this->bit($state * 4 + $pos)) {
                $last = $offset ? ord($out[$offset - 1]) : 0;
                $base = 1174 + ($last >> (8 - $lc)) * 768;
                $node = 1;
                if ($state >= 7) {
                    $match = ord($out[$offset - $dist[0]]);
                    while ($node < 256) {
                        $predict = ($match >> 7) & 1;
                        $match <<= 1;
                        $digit = $this->bit($base + 256 + $predict * 256 + $node);
                        $node = 2 * $node + $digit;
                        if ($digit !== $predict) break;
                    }
                }
                while ($node < 256) $node = 2 * $node + $this->bit($base + $node);
                $out .= chr($node & 255);
                $state = $state < 4 ? 0 : ($state < 10 ? $state - 3 : $state - 6);
            } else {
                if (!$this->bit(48 + $state)) {
                    $length = $this->length(144, $pos);
                    $dist = [$this->distance($length), $dist[0], $dist[1], $dist[2]];
                    $state = $state < 7 ? 7 : 10;
                } else {
                    $short = false;
                    if (!$this->bit(60 + $state)) {
                        $short = !$this->bit(96 + $state * 4 + $pos);
                    } else {
                        $index = !$this->bit(72 + $state) ? 1 : (2 + $this->bit(84 + $state));
                        $d = $dist[$index];
                        for (; $index > 0; --$index) $dist[$index] = $dist[$index - 1];
                        $dist[0] = $d;
                    }
                    $length = $short ? 1 : $this->length(466, $pos);
                    $state = $state < 7 ? ($short ? 9 : 8) : 11;
                }
                $d = $dist[0];
                if ($d > $offset || $offset + $length > $size) {
                    throw new UnexpectedValueException('Invalid LZMA match');
                }
                $chunk = substr($out, $offset - $d, min($length, $d));
                if ($length > $d) $chunk = substr(str_repeat($chunk, intdiv($length + $d - 1, $d)), 0, $length);
                $out .= $chunk;
            }
            if ($target === 7 && strlen($out) >= 7) {
                if ($out[0] !== "\1" || !in_array(ord($out[1]), [0, 12, 13], true) || $out[2] !== "\0") {
                    throw new UnexpectedValueException('Unknown structure container');
                }
                $end = 7 + unpack('V', $out, 3)[1];
                if ($end < 9 || $end > $size || $end > 16777223) {
                    throw new UnexpectedValueException('Invalid or oversized metadata');
                }
                $target = $metadataOnly ? $end : $size;
            }
        }
        return $out;
    }
}
