'use client';

import { useEffect } from 'react';
import L from 'leaflet';
import { CircleMarker, MapContainer, Polyline, Popup, TileLayer, useMap } from 'react-leaflet';
import type { Device, LocationPoint } from '@/services/api';

type MapDevice = Pick<Device, 'id' | 'name' | 'online' | 'stale' | 'batteryPct' | 'location'>;

type Props = {
  devices: MapDevice[];
  selectedId?: string | null;
  history?: LocationPoint[];
  height?: number;
  onSelect?: (id: string) => void;
};

function FitView({ devices, history, selectedId }: { devices: MapDevice[]; history?: LocationPoint[]; selectedId?: string | null }) {
  const map = useMap();
  useEffect(() => {
    const points: [number, number][] = [];
    if (history && history.length > 0 && selectedId) {
      for (const p of history) points.push([p.lat, p.lon]);
    } else if (selectedId) {
      const selected = devices.find((d) => d.id === selectedId);
      if (selected?.location) points.push([selected.location.lat, selected.location.lon]);
    }
    if (points.length === 0) {
      for (const d of devices) if (d.location) points.push([d.location.lat, d.location.lon]);
    }
    if (points.length === 0) return;
    if (points.length === 1) {
      map.setView(points[0], 15);
    } else {
      map.fitBounds(L.latLngBounds(points), { padding: [36, 36], maxZoom: 16 });
    }
  }, [map, devices, history, selectedId]);
  return null;
}

export default function MapView({ devices, selectedId, history, height = 380, onSelect }: Props) {
  const withPosition = devices.filter((d) => d.location);
  const selected = devices.find((d) => d.id === selectedId);
  const center: [number, number] = selected?.location
    ? [selected.location.lat, selected.location.lon]
    : withPosition[0]?.location
      ? [withPosition[0].location!.lat, withPosition[0].location!.lon]
      : [20, 0];

  return (
    <div className="overflow-hidden rounded-xl border border-slate-200" style={{ height }}>
      <MapContainer center={center} zoom={withPosition.length > 0 ? 13 : 2} style={{ height: '100%', width: '100%' }} scrollWheelZoom>
        <TileLayer
          attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
          url="https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png"
        />
        {history && history.length > 1 && (
          <Polyline positions={history.map((p) => [p.lat, p.lon] as [number, number])} pathOptions={{ color: '#0f6f68', weight: 3, opacity: 0.75 }} />
        )}
        {history?.map((p, index) => (
          <CircleMarker key={`${p.ts}-${index}`} center={[p.lat, p.lon]} radius={3} pathOptions={{ color: '#0f6f68', fillColor: '#ffffff', fillOpacity: 1, weight: 1.5 }}>
            <Popup>
              <div className="text-xs">
                <div className="font-semibold">{new Date(p.ts).toLocaleString()}</div>
                <div>{p.lat.toFixed(5)}, {p.lon.toFixed(5)}</div>
                {p.accuracyMeters != null && <div>Accuracy ±{Math.round(p.accuracyMeters)} m</div>}
                {p.batteryPct != null && <div>Battery {Math.round(p.batteryPct)}%</div>}
              </div>
            </Popup>
          </CircleMarker>
        ))}
        {withPosition.map((d) => {
          const isSelected = d.id === selectedId;
          const color = d.online && !d.stale ? '#12857c' : d.stale ? '#d97706' : '#64748b';
          return (
            <CircleMarker
              key={d.id}
              center={[d.location!.lat, d.location!.lon]}
              radius={isSelected ? 11 : 9}
              pathOptions={{ color: isSelected ? '#0a3431' : '#ffffff', weight: isSelected ? 4 : 2, fillColor: color, fillOpacity: 0.92 }}
              eventHandlers={{ click: () => onSelect?.(d.id) }}
            >
              <Popup>
                <div className="min-w-[160px] text-xs">
                  <div className="text-sm font-semibold">{d.name}</div>
                  <div className="mt-1">{d.stale ? 'Location is stale' : d.online ? 'Online' : 'Offline'}</div>
                  {d.batteryPct != null && <div>Battery {Math.round(d.batteryPct)}%</div>}
                  <div className="mt-1 text-slate-500">Updated {d.location!.ts ? new Date(d.location!.ts).toLocaleString() : 'never'}</div>
                </div>
              </Popup>
            </CircleMarker>
          );
        })}
        <FitView devices={devices} history={history} selectedId={selectedId} />
      </MapContainer>
    </div>
  );
}
