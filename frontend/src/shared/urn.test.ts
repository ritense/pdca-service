import { describe, expect, it } from 'vitest';
import { facetwaardeUuid, formatUrn, parseUrn, producttypeCode, UrnKind } from './urn';

const VOORBEELDEN: [UrnKind, string, string][] = [
  ['persoon', '999993653', 'urn:pdca:brp:persoon:999993653'],
  ['object', 'obj-1', 'urn:pdca:objecten:object:obj-1'],
  ['klant', '999993653', 'urn:pdca:openklant:klant:999993653'],
  ['medewerker', '30000000-0000-0000-0000-000000000021', 'urn:pdca:openorganisatie:medewerker:30000000-0000-0000-0000-000000000021'],
  ['producttype', 'SCHULDHULP', 'urn:pdca:openproduct:producttype:SCHULDHULP'],
  ['product', '4b6f-11', 'urn:pdca:openproduct:product:4b6f-11'],
  ['facetwaarde', '77777777-0000-0000-0000-000000000001', 'urn:pdca:openproduct:facetwaarde:77777777-0000-0000-0000-000000000001'],
  ['contactmoment', 'c-1', 'urn:pdca:openklant:klantcontact:c-1'],
  ['dossier', 'uuid:4b6f', 'urn:pdca:gzac:dossier:uuid:4b6f'],
];

describe('formatUrn', () => {
  it.each(VOORBEELDEN)('formats a %s URN', (kind, id, urn) => {
    expect(formatUrn(kind, id)).toBe(urn);
  });
});

describe('parseUrn', () => {
  it.each(VOORBEELDEN)('parses a %s URN back', (kind, id, urn) => {
    expect(parseUrn(urn)).toEqual({ kind, id });
  });

  it('keeps colons in the id', () => {
    expect(parseUrn('urn:pdca:gzac:dossier:a:b:c')).toEqual({ kind: 'dossier', id: 'a:b:c' });
  });

  it.each([
    [null],
    [undefined],
    [''],
    ['urn:pdca:'],
    ['urn:pdca:brp'],
    ['urn:pdca:brp:persoon'],
    ['urn:pdca:brp:persoon:'],
    ['urn:pdca:brp:onbekend:1'],
    ['urn:pdca:objecten:persoon:1'],
    ['urn:other:brp:persoon:1'],
    ['https://openplan.example/api/v1/doelen/1'],
  ])('rejects %j', value => {
    expect(parseUrn(value)).toBeNull();
  });
});

describe('producttypeCode', () => {
  it('reads the code of a producttype URN', () => {
    expect(producttypeCode('urn:pdca:openproduct:producttype:SCHULDHULP')).toBe('SCHULDHULP');
  });

  it('is null for anything else', () => {
    expect(producttypeCode('urn:pdca:brp:persoon:1')).toBeNull();
    expect(producttypeCode('SCHULDHULP')).toBeNull();
    expect(producttypeCode(undefined)).toBeNull();
  });
});

describe('facetwaardeUuid', () => {
  it('reads the facet value uuid of a facetwaarde URN', () => {
    expect(facetwaardeUuid('urn:pdca:openproduct:facetwaarde:77777777-0000-0000-0000-000000000001'))
      .toBe('77777777-0000-0000-0000-000000000001');
  });

  it('is null for anything else', () => {
    expect(facetwaardeUuid('urn:pdca:openproduct:producttype:SCHULDHULP')).toBeNull();
    expect(facetwaardeUuid(null)).toBeNull();
  });
});
