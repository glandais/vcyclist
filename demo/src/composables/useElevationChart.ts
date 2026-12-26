import {
    Chart,
    Filler,
    Legend,
    LinearScale,
    LineController,
    LineElement,
    PointElement,
    Title,
    Tooltip,
} from 'chart.js';
import { onUnmounted, type Ref, shallowRef, watch } from 'vue';
import type { CoordinatesElevationDto } from '@glandais/vcyclist-elevation';
import { cumulativeDistances } from '~/utils/geo';

// Idempotent, and the GPX view registers the same set plus the zoom plugin — this view does not
// need zoom, so it registers only what it draws.
Chart.register(
    LineController,
    LinearScale,
    PointElement,
    LineElement,
    Title,
    Tooltip,
    Legend,
    Filler
);

const formatDistance = (meters: number) =>
    meters >= 1000 ? `${(meters / 1000).toFixed(2)} km` : `${meters.toFixed(0)} m`;

export function useElevationChart(
    canvasRef: Ref<HTMLCanvasElement | null>,
    profile: Ref<CoordinatesElevationDto[]>
) {
    const chart = shallowRef<Chart | null>(null);

    const render = () => {
        const canvas = canvasRef.value;
        if (!canvas) {
            return;
        }

        const data = profile.value;
        if (data.length === 0) {
            chart.value?.destroy();
            chart.value = null;
            return;
        }

        const distances = cumulativeDistances(data);
        // Positions, not labels: simplification leaves points 25 m or 2 km apart, and a category
        // axis would draw both at the same width, so the slopes on screen would be wrong.
        const points = data.map((p, i) => ({ x: distances[i], y: p.elevation }));

        if (chart.value) {
            chart.value.data.datasets[0].data = points;
            chart.value.update('none');
            return;
        }

        chart.value = new Chart(canvas, {
            type: 'line',
            data: {
                datasets: [
                    {
                        label: 'Elevation (m)',
                        data: points,
                        borderColor: '#2c5aa0',
                        backgroundColor: 'rgba(44, 90, 160, 0.15)',
                        borderWidth: 2,
                        pointRadius: 0,
                        fill: true,
                        tension: 0.1,
                    },
                ],
            },
            options: {
                responsive: true,
                maintainAspectRatio: false,
                interaction: { mode: 'index', intersect: false },
                plugins: {
                    legend: { display: false },
                    tooltip: {
                        callbacks: {
                            title: items => formatDistance(items[0].parsed.x as number),
                            label: context =>
                                `Elevation: ${(context.parsed.y as number).toFixed(1)} m`,
                        },
                    },
                },
                scales: {
                    x: {
                        type: 'linear',
                        title: { display: true, text: 'Distance' },
                        ticks: {
                            maxTicksLimit: 10,
                            callback: value => formatDistance(Number(value)),
                        },
                    },
                    y: {
                        title: { display: true, text: 'Elevation (m)' },
                        ticks: { callback: value => `${Number(value).toFixed(0)} m` },
                    },
                },
            },
        });
    };

    const resize = () => {
        chart.value?.resize();
    };

    watch(profile, render);
    onUnmounted(() => {
        chart.value?.destroy();
        chart.value = null;
    });

    return { chart, render, resize };
}
