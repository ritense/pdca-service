import { describe, expect, it } from 'vitest';
import type { Subdoel } from '../shared/types';
import { sorteerSubdoelen, STANDAARD_VOLGORDE } from './subdoelVolgorde';

const EINDDATA: Record<string, string> = { a: '2026-12-01', d: '2026-09-01', b: '2027-02-01' };

const subdoel = (uuid: string, naam: string, beoogdeStartdatum: string, startdatum?: string): Subdoel => ({
  uuid, naam, status: 'gepland', beoogdeStartdatum: beoogdeStartdatum || undefined, startdatum,
  beoogdeEinddatum: EINDDATA[uuid],
});

const SUBDOELEN = [
  subdoel('a', 'Taalcursus', '2026-03-01'),
  // Started: its startdatum counts, not the beoogde one.
  subdoel('b', 'cv maken', '2026-04-01', '2026-01-15'),
  subdoel('c', 'Werkervaring', ''),
  subdoel('d', 'Budgetcoaching', '2026-02-01'),
];

const volgorde = (key: Parameters<typeof sorteerSubdoelen>[1]) => sorteerSubdoelen(SUBDOELEN, key).map(d => d.uuid);

describe('sorteerSubdoelen', () => {
  it('starts with the start, oldest first, and leaves the input alone', () => {
    const resultaat = sorteerSubdoelen(SUBDOELEN, STANDAARD_VOLGORDE);
    expect(resultaat.map(d => d.uuid)).toEqual(['b', 'd', 'a', 'c']);
    expect(SUBDOELEN.map(d => d.uuid)).toEqual(['a', 'b', 'c', 'd']);
  });

  it('sorts on the startdatum, else the beoogde startdatum, both ways, without a date last', () => {
    expect(volgorde('startdatum-op')).toEqual(['b', 'd', 'a', 'c']);
    expect(volgorde('startdatum-af')).toEqual(['a', 'd', 'b', 'c']);
  });

  it('sorts on the beoogde einddatum both ways, without a date last', () => {
    expect(volgorde('einddatum-op')).toEqual(['d', 'a', 'b', 'c']);
    expect(volgorde('einddatum-af')).toEqual(['b', 'a', 'd', 'c']);
  });

  it('sorts alphabetically on the name ignoring case', () => {
    expect(volgorde('titel-op')).toEqual(['d', 'b', 'a', 'c']);
    expect(volgorde('titel-af')).toEqual(['c', 'a', 'b', 'd']);
  });

  it('keeps the order they were added in between equal keys', () => {
    const gelijk = [subdoel('x', 'Zelfde', '2026-01-01'), subdoel('y', 'Zelfde', '2026-01-01')];
    expect(sorteerSubdoelen(gelijk, 'titel-af').map(d => d.uuid)).toEqual(['x', 'y']);
    expect(sorteerSubdoelen(gelijk, 'startdatum-af').map(d => d.uuid)).toEqual(['x', 'y']);
  });
});
